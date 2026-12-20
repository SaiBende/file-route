package io.github.saibende.fileroute.internal.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.saibende.fileroute.FileRoute;
import io.github.saibende.fileroute.FileRouteHandler;
import io.github.saibende.fileroute.FileRouter;
import io.github.saibende.fileroute.StoredFile;
import io.github.saibende.fileroute.UploadFile;
import io.github.saibende.fileroute.UploadPrincipal;
import io.github.saibende.fileroute.UploadRequestContext;
import io.github.saibende.fileroute.UploadRoute;
import io.github.saibende.fileroute.config.FileRouteProperties;
import io.github.saibende.fileroute.internal.FileRouteConfigurationException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.util.unit.DataSize;

class FileRouteRegistryTest {

  private static final DataSize GLOBAL_MAX_FILE_SIZE = DataSize.ofMegabytes(10);

  @Test
  void registersValidRoutesAndResolvesTypes() {
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(ValidRouter.class)) {
      FileRouteRegistry registry = new FileRouteRegistry(context, properties());

      assertEquals(2, registry.size());
      assertFalse(registry.isEmpty());
      assertTrue(registry.find("missing").isEmpty());

      RegisteredFileRoute<?, ?> avatar = registry.find("user-avatar").orElseThrow();
      assertEquals("Avatar upload", avatar.route().description());
      assertEquals(DataSize.ofMegabytes(5), avatar.route().maxSize());
      assertEquals(2, avatar.route().maxFiles());
      assertTrue(avatar.route().allowedTypes().contains(MediaType.IMAGE_PNG));
      assertTrue(avatar.route().allowedTypes().contains(MediaType.parseMediaType("image/*")));
      assertEquals(Meta.class, avatar.metadataType().resolve());
      assertEquals(Result.class, avatar.resultType().resolve());
      assertEquals("avatar", avatar.method().getName());
      assertFalse(avatar.beanName().isBlank());

      RegisteredFileRoute<?, ?> document = registry.find("document").orElseThrow();
      assertEquals(GLOBAL_MAX_FILE_SIZE, document.route().maxSize());
      assertEquals(Void.class, document.metadataType().resolve());
      assertEquals(Void.class, document.resultType().resolve());
    }
  }

  @Test
  void invokesMiddlewareAndCompletionHandler() throws Exception {
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(ValidRouter.class)) {
      FileRouteRegistry registry = new FileRouteRegistry(context, properties());
      RegisteredFileRoute<?, ?> avatar = registry.find("user-avatar").orElseThrow();

      UploadRequestContext requestContext = requestContext(avatar.route());
      Object metadata = avatar.invokeMiddleware(requestContext);
      assertEquals(new Meta("user-1"), metadata);

      StoredFile storedFile =
          new StoredFile(
              "upload-1", "uploads/avatar.png", 128, "image/png", "avatar.png", "\"etag\"", null);
      assertEquals(
          new Result("uploads/avatar.png:user-1"), avatar.invokeComplete(storedFile, metadata));
    }
  }

  @Test
  void startsWithoutRoutes() {
    try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
      context.refresh();
      FileRouteRegistry registry = new FileRouteRegistry(context, properties());
      assertTrue(registry.isEmpty());
      assertEquals(0, registry.size());
    }
  }

  @Test
  void allowsRouterWithoutRouteMethods() {
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(EmptyRouter.class)) {
      FileRouteRegistry registry = new FileRouteRegistry(context, properties());
      assertTrue(registry.isEmpty());
    }
  }

  @Test
  void rejectsInvalidSlug() {
    assertStartupError(InvalidSlugRouter.class, "invalid slug 'User Avatar'");
  }

  @Test
  void rejectsNonPositiveMaxFiles() {
    assertStartupError(InvalidMaxFilesRouter.class, "maxFiles must be at least one");
  }

  @Test
  void rejectsInvalidMaxSize() {
    assertStartupError(InvalidMaxSizeRouter.class, "invalid maxSize 'not-a-size'");
  }

  @Test
  void rejectsZeroMaxSize() {
    assertStartupError(ZeroMaxSizeRouter.class, "maxSize must be greater than zero");
  }

  @Test
  void rejectsRouteMaxSizeAboveGlobalLimit() {
    assertStartupError(
        AboveGlobalLimitRouter.class, "maxSize '20MB' exceeds the global limit 10485760 bytes");
  }

  @Test
  void rejectsInvalidAllowedType() {
    assertStartupError(InvalidTypeRouter.class, "invalid allowed type 'image'");
  }

  @Test
  void rejectsAllowedTypeWithParameters() {
    assertStartupError(ParameterizedTypeRouter.class, "must not include parameters");
  }

  @Test
  void rejectsBlankAllowedType() {
    assertStartupError(BlankTypeRouter.class, "has a blank allowed type");
  }

  @Test
  void rejectsDuplicateSlug() {
    assertStartupError(DuplicateSlugRouter.class, "Duplicate route slug 'duplicate'");
  }

  @Test
  void rejectsNonPublicRouteMethod() {
    assertStartupError(NonPublicRouter.class, "must be public");
  }

  @Test
  void rejectsStaticRouteMethod() {
    assertStartupError(StaticRouter.class, "must not be static");
  }

  @Test
  void rejectsParameterizedRouteMethod() {
    assertStartupError(ParameterizedRouteRouter.class, "must not declare parameters");
  }

  @Test
  void rejectsWrongReturnType() {
    assertStartupError(WrongReturnTypeRouter.class, "must return FileRouteHandler<M, R>");
  }

  @Test
  void rejectsRawFileRouteHandler() {
    assertStartupError(RawHandlerRouter.class, "must declare concrete metadata and result types");
  }

  @Test
  void rejectsWildcardFileRouteHandler() {
    assertStartupError(
        WildcardHandlerRouter.class, "must declare concrete metadata and result types");
  }

  @Test
  void rejectsGenericRouteMethod() {
    assertStartupError(
        GenericMethodRouter.class, "must declare concrete metadata and result types");
  }

  @Test
  void rejectsNullHandler() {
    assertStartupError(NullHandlerRouter.class, "returned null");
  }

  @Test
  void rejectsThrowingRouteMethod() {
    assertStartupError(ThrowingRouter.class, "threw java.lang.IllegalStateException: boom");
  }

  @Test
  void rejectsNonPositiveGlobalLimit() {
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(EmptyRouter.class)) {
      FileRouteProperties properties = properties();
      properties.getLimits().setMaxFileSize(DataSize.ofBytes(0));

      FileRouteConfigurationException exception =
          assertThrows(
              FileRouteConfigurationException.class,
              () -> new FileRouteRegistry(context, properties));
      assertTrue(exception.getMessage().contains("max-file-size must be greater than zero"));
    }
  }

  @Test
  void reportsMultipleErrorsTogether() {
    FileRouteConfigurationException exception = startupFailure(MultipleErrorsRouter.class);
    assertTrue(exception.getMessage().contains("invalid slug 'Bad Slug'"));
    assertTrue(exception.getMessage().contains("maxFiles must be at least one"));
    assertEquals(2, exception.errors().size());
  }

  private static void assertStartupError(Class<?> routerClass, String expectedMessage) {
    FileRouteConfigurationException exception = startupFailure(routerClass);
    assertTrue(
        exception.getMessage().contains(expectedMessage),
        () ->
            "Expected error containing '"
                + expectedMessage
                + "' but got:\n"
                + exception.getMessage());
  }

  private static FileRouteConfigurationException startupFailure(Class<?>... routerClasses) {
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(routerClasses)) {
      return assertThrows(
          FileRouteConfigurationException.class,
          () -> new FileRouteRegistry(context, properties()));
    }
  }

  private static FileRouteProperties properties() {
    FileRouteProperties properties = new FileRouteProperties();
    properties.getLimits().setMaxFileSize(GLOBAL_MAX_FILE_SIZE);
    return properties;
  }

  private static UploadRequestContext requestContext(UploadRoute route) {
    return new UploadRequestContext() {
      @Override
      public UploadRoute route() {
        return route;
      }

      @Override
      public List<UploadFile> files() {
        return List.of(new UploadFile("avatar.png", 128, "image/png"));
      }

      @Override
      public Optional<UploadPrincipal> principal() {
        return Optional.of(new UploadPrincipal("user-1", "Sai"));
      }

      @Override
      public HttpServletRequest request() {
        return null;
      }
    };
  }

  private static <M, R> FileRouteHandler<M, R> handler() {
    return new FileRouteHandler<>(context -> null, (file, metadata) -> null);
  }

  @FileRouter
  public static class ValidRouter {

    @FileRoute(
        slug = "user-avatar",
        description = "Avatar upload",
        maxSize = "5MB",
        maxFiles = 2,
        allowedTypes = {"image/png", "image/*"})
    public FileRouteHandler<Meta, Result> avatar() {
      return new FileRouteHandler<>(
          context -> new Meta(context.requirePrincipal().id()),
          (file, metadata) -> new Result(file.key() + ":" + metadata.userId()));
    }

    @FileRoute(slug = "document")
    public FileRouteHandler<Void, Void> document() {
      return FileRouteHandler.<Void>withoutMetadata((file, metadata) -> null);
    }
  }

  @FileRouter
  public static class EmptyRouter {}

  @FileRouter
  public static class InvalidSlugRouter {

    @FileRoute(slug = "User Avatar")
    public FileRouteHandler<Meta, Result> route() {
      return handler();
    }
  }

  @FileRouter
  public static class InvalidMaxFilesRouter {

    @FileRoute(slug = "max-files", maxFiles = 0)
    public FileRouteHandler<Meta, Result> route() {
      return handler();
    }
  }

  @FileRouter
  public static class InvalidMaxSizeRouter {

    @FileRoute(slug = "max-size", maxSize = "not-a-size")
    public FileRouteHandler<Meta, Result> route() {
      return handler();
    }
  }

  @FileRouter
  public static class ZeroMaxSizeRouter {

    @FileRoute(slug = "zero-size", maxSize = "0B")
    public FileRouteHandler<Meta, Result> route() {
      return handler();
    }
  }

  @FileRouter
  public static class AboveGlobalLimitRouter {

    @FileRoute(slug = "above-global", maxSize = "20MB")
    public FileRouteHandler<Meta, Result> route() {
      return handler();
    }
  }

  @FileRouter
  public static class InvalidTypeRouter {

    @FileRoute(slug = "invalid-type", allowedTypes = "image")
    public FileRouteHandler<Meta, Result> route() {
      return handler();
    }
  }

  @FileRouter
  public static class ParameterizedTypeRouter {

    @FileRoute(slug = "parameterized-type", allowedTypes = "image/png; charset=UTF-8")
    public FileRouteHandler<Meta, Result> route() {
      return handler();
    }
  }

  @FileRouter
  public static class BlankTypeRouter {

    @FileRoute(slug = "blank-type", allowedTypes = "")
    public FileRouteHandler<Meta, Result> route() {
      return handler();
    }
  }

  @FileRouter
  public static class DuplicateSlugRouter {

    @FileRoute(slug = "duplicate")
    public FileRouteHandler<Meta, Result> first() {
      return handler();
    }

    @FileRoute(slug = "duplicate")
    public FileRouteHandler<Meta, Result> second() {
      return handler();
    }
  }

  @FileRouter
  public static class NonPublicRouter {

    @FileRoute(slug = "non-public")
    private FileRouteHandler<Meta, Result> route() {
      return handler();
    }
  }

  @FileRouter
  public static class StaticRouter {

    @FileRoute(slug = "static")
    public static FileRouteHandler<Meta, Result> route() {
      return handler();
    }
  }

  @FileRouter
  public static class ParameterizedRouteRouter {

    @FileRoute(slug = "parameterized-route")
    public FileRouteHandler<Meta, Result> route(String ignored) {
      return handler();
    }
  }

  @FileRouter
  public static class WrongReturnTypeRouter {

    @FileRoute(slug = "wrong-return")
    public String route() {
      return "not a handler";
    }
  }

  @FileRouter
  public static class RawHandlerRouter {

    @FileRoute(slug = "raw-handler")
    @SuppressWarnings("rawtypes")
    public FileRouteHandler route() {
      return new FileRouteHandler<Meta, Result>(context -> null, (file, metadata) -> null);
    }
  }

  @FileRouter
  public static class WildcardHandlerRouter {

    @FileRoute(slug = "wildcard-handler")
    public FileRouteHandler<?, ?> route() {
      return new FileRouteHandler<Meta, Result>(context -> null, (file, metadata) -> null);
    }
  }

  @FileRouter
  public static class GenericMethodRouter {

    @FileRoute(slug = "generic-method")
    public <T> FileRouteHandler<T, Result> route() {
      return new FileRouteHandler<T, Result>(context -> null, (file, metadata) -> null);
    }
  }

  @FileRouter
  public static class NullHandlerRouter {

    @FileRoute(slug = "null-handler")
    public FileRouteHandler<Meta, Result> route() {
      return null;
    }
  }

  @FileRouter
  public static class ThrowingRouter {

    @FileRoute(slug = "throwing")
    public FileRouteHandler<Meta, Result> route() {
      throw new IllegalStateException("boom");
    }
  }

  @FileRouter
  public static class MultipleErrorsRouter {

    @FileRoute(slug = "Bad Slug", maxFiles = 0)
    public FileRouteHandler<Meta, Result> route() {
      return handler();
    }
  }

  public record Meta(String userId) {}

  public record Result(String value) {}
}
