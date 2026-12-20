package io.github.saibende.fileroute.internal.registry;

import io.github.saibende.fileroute.FileRoute;
import io.github.saibende.fileroute.FileRouteHandler;
import io.github.saibende.fileroute.FileRouter;
import io.github.saibende.fileroute.UploadRoute;
import io.github.saibende.fileroute.config.FileRouteProperties;
import io.github.saibende.fileroute.internal.FileRouteConfigurationException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.ApplicationContext;
import org.springframework.core.ResolvableType;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.util.ReflectionUtils;
import org.springframework.util.unit.DataSize;

/**
 * Discovers and validates file routes declared by {@link FileRouter} beans.
 *
 * <p>This is an internal type. It is public so auto-configuration and tests can use it across
 * packages, but it is not part of the supported public API.
 */
public final class FileRouteRegistry {

  private static final Pattern SLUG_PATTERN = Pattern.compile("[a-z0-9](?:[a-z0-9-]*[a-z0-9])?");

  private final Map<String, RegisteredFileRoute<?, ?>> routes;

  /**
   * Discovers and validates all routes in the application context.
   *
   * @param applicationContext application context containing router beans
   * @param properties starter configuration
   * @throws FileRouteConfigurationException when configuration is invalid
   */
  public FileRouteRegistry(ApplicationContext applicationContext, FileRouteProperties properties) {
    Objects.requireNonNull(applicationContext, "applicationContext");
    Objects.requireNonNull(properties, "properties");

    DataSize globalMaxFileSize =
        properties.getLimits() == null ? null : properties.getLimits().getMaxFileSize();
    if (globalMaxFileSize == null || globalMaxFileSize.toBytes() <= 0) {
      throw new FileRouteConfigurationException(
          List.of("fileroute.limits.max-file-size must be greater than zero"));
    }

    Map<String, RegisteredFileRoute<?, ?>> discovered =
        discoverRoutes(applicationContext, globalMaxFileSize);
    this.routes = Collections.unmodifiableMap(discovered);
  }

  /** Returns all registered routes in discovery order. */
  public Collection<RegisteredFileRoute<?, ?>> routes() {
    return routes.values();
  }

  /**
   * Finds a route by slug.
   *
   * @param slug route slug
   * @return the route, or empty when no route is registered with that slug
   */
  public Optional<RegisteredFileRoute<?, ?>> find(String slug) {
    return Optional.ofNullable(routes.get(slug));
  }

  /** Returns the number of registered routes. */
  public int size() {
    return routes.size();
  }

  /** Returns whether no routes are registered. */
  public boolean isEmpty() {
    return routes.isEmpty();
  }

  private static Map<String, RegisteredFileRoute<?, ?>> discoverRoutes(
      ApplicationContext applicationContext, DataSize globalMaxFileSize) {
    Map<String, Object> routerBeans =
        new TreeMap<>(applicationContext.getBeansWithAnnotation(FileRouter.class));
    Map<String, RegisteredFileRoute<?, ?>> routes = new LinkedHashMap<>();
    List<String> errors = new ArrayList<>();

    for (Map.Entry<String, Object> entry : routerBeans.entrySet()) {
      String beanName = entry.getKey();
      Object bean = entry.getValue();
      Class<?> targetClass = AopUtils.getTargetClass(bean);
      if (targetClass == null) {
        errors.add("Could not determine the target class for file router bean '" + beanName + "'");
        continue;
      }

      Object target = AopProxyUtils.getSingletonTarget(bean);
      Object targetInstance = target == null ? bean : target;
      Method[] methods =
          ReflectionUtils.getUniqueDeclaredMethods(
              targetClass, ReflectionUtils.USER_DECLARED_METHODS);
      Arrays.sort(
          methods, Comparator.comparing(Method::getName).thenComparing(Method::toGenericString));

      for (Method method : methods) {
        FileRoute annotation = AnnotatedElementUtils.findMergedAnnotation(method, FileRoute.class);
        if (annotation == null) {
          continue;
        }
        processRoute(
            beanName,
            targetInstance,
            targetClass,
            method,
            annotation,
            globalMaxFileSize,
            routes,
            errors);
      }
    }

    if (!errors.isEmpty()) {
      throw new FileRouteConfigurationException(errors);
    }
    return routes;
  }

  private static void processRoute(
      String beanName,
      Object bean,
      Class<?> targetClass,
      Method method,
      FileRoute annotation,
      DataSize globalMaxFileSize,
      Map<String, RegisteredFileRoute<?, ?>> routes,
      List<String> errors) {
    String label = targetClass.getName() + "#" + method.getName();
    HandlerTypes handlerTypes = resolveHandlerTypes(method, targetClass, label, errors);
    if (handlerTypes == null) {
      return;
    }

    UploadRoute route = resolveRoute(annotation, globalMaxFileSize, label, errors);
    if (route == null) {
      return;
    }

    Object handlerObject = invokeRouteMethod(bean, method, label, errors);
    if (handlerObject == null) {
      return;
    }
    if (!(handlerObject instanceof FileRouteHandler<?, ?> handler)) {
      errors.add(label + " must return a FileRouteHandler<M, R>");
      return;
    }

    RegisteredFileRoute<?, ?> existing = routes.get(route.slug());
    if (existing != null) {
      errors.add(
          "Duplicate route slug '"
              + route.slug()
              + "' declared by "
              + label
              + "; already declared by "
              + existing.label());
      return;
    }

    routes.put(
        route.slug(),
        new RegisteredFileRoute<>(
            route,
            handler,
            handlerTypes.metadataType(),
            handlerTypes.resultType(),
            beanName,
            method));
  }

  private static HandlerTypes resolveHandlerTypes(
      Method method, Class<?> targetClass, String label, List<String> errors) {
    boolean valid = true;
    int modifiers = method.getModifiers();
    if (!Modifier.isPublic(modifiers)) {
      errors.add(label + " must be public");
      valid = false;
    }
    if (Modifier.isStatic(modifiers)) {
      errors.add(label + " must not be static");
      valid = false;
    }
    if (Modifier.isAbstract(modifiers)) {
      errors.add(label + " must not be abstract");
      valid = false;
    }
    if (method.getParameterCount() != 0) {
      errors.add(label + " must not declare parameters");
      valid = false;
    }
    if (!FileRouteHandler.class.isAssignableFrom(method.getReturnType())) {
      errors.add(label + " must return FileRouteHandler<M, R>");
      valid = false;
    }
    if (!valid) {
      return null;
    }

    ResolvableType handlerType = ResolvableType.forMethodReturnType(method, targetClass);
    ResolvableType metadataType = handlerType.getGeneric(0);
    ResolvableType resultType = handlerType.getGeneric(1);
    if (!isConcreteType(metadataType) || !isConcreteType(resultType)) {
      errors.add(
          label
              + " must declare concrete metadata and result types, for example"
              + " FileRouteHandler<AvatarMeta, AvatarResult>");
      return null;
    }
    return new HandlerTypes(metadataType, resultType);
  }

  private static UploadRoute resolveRoute(
      FileRoute annotation, DataSize globalMaxFileSize, String label, List<String> errors) {
    boolean valid = true;

    String slug = annotation.slug();
    if (slug == null || !SLUG_PATTERN.matcher(slug).matches()) {
      errors.add(
          label + " has invalid slug '" + slug + "'; expected [a-z0-9](?:[a-z0-9-]*[a-z0-9])?");
      valid = false;
    }

    if (annotation.maxFiles() < 1) {
      errors.add(label + " maxFiles must be at least one");
      valid = false;
    }

    DataSize maxSize = globalMaxFileSize;
    String rawMaxSize = annotation.maxSize();
    if (rawMaxSize != null && !rawMaxSize.isBlank()) {
      try {
        maxSize = DataSize.parse(rawMaxSize);
      } catch (IllegalArgumentException ex) {
        errors.add(label + " has invalid maxSize '" + rawMaxSize + "'");
        maxSize = null;
        valid = false;
      }
    }
    if (maxSize != null && maxSize.toBytes() <= 0) {
      errors.add(label + " maxSize must be greater than zero");
      valid = false;
    } else if (maxSize != null && maxSize.compareTo(globalMaxFileSize) > 0) {
      errors.add(
          label
              + " maxSize '"
              + rawMaxSize
              + "' exceeds the global limit "
              + globalMaxFileSize.toBytes()
              + " bytes");
      valid = false;
    }

    Set<MediaType> allowedTypes = new LinkedHashSet<>();
    for (String rawType : annotation.allowedTypes()) {
      if (rawType == null || rawType.isBlank()) {
        errors.add(label + " has a blank allowed type");
        valid = false;
        continue;
      }
      try {
        MediaType mediaType = MediaType.parseMediaType(rawType);
        if (!mediaType.getParameters().isEmpty()) {
          errors.add(label + " allowed type '" + rawType + "' must not include parameters");
          valid = false;
          continue;
        }
        allowedTypes.add(mediaType);
      } catch (InvalidMediaTypeException ex) {
        errors.add(label + " has invalid allowed type '" + rawType + "'");
        valid = false;
      }
    }

    if (!valid) {
      return null;
    }
    return new UploadRoute(
        slug, annotation.description(), maxSize, annotation.maxFiles(), allowedTypes);
  }

  private static Object invokeRouteMethod(
      Object bean, Method method, String label, List<String> errors) {
    try {
      ReflectionUtils.makeAccessible(method);
      Object result = method.invoke(bean);
      if (result == null) {
        errors.add(label + " returned null; expected a FileRouteHandler<M, R>");
      }
      return result;
    } catch (InvocationTargetException ex) {
      Throwable cause = ex.getTargetException();
      errors.add(
          label
              + " threw "
              + cause.getClass().getName()
              + (cause.getMessage() == null ? "" : ": " + cause.getMessage()));
      return null;
    } catch (ReflectiveOperationException | IllegalArgumentException ex) {
      errors.add(label + " could not be invoked: " + ex.getMessage());
      return null;
    }
  }

  private static boolean isConcreteType(ResolvableType type) {
    if (type == ResolvableType.NONE || type.getType() == null) {
      return false;
    }
    Type resolvedType = type.getType();
    return !(resolvedType instanceof TypeVariable<?>)
        && !(resolvedType instanceof WildcardType)
        && type.resolve() != null;
  }

  private record HandlerTypes(ResolvableType metadataType, ResolvableType resultType) {}
}
