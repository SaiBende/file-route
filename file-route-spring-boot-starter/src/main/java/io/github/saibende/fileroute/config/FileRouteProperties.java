package io.github.saibende.fileroute.config;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

/** Configuration properties for the File Route starter. */
@ConfigurationProperties(prefix = "fileroute")
public class FileRouteProperties {

  /** Whether the File Route starter's auto-configuration and endpoints are enabled. */
  private boolean enabled = true;

  /** Base path for the starter's presign, complete, and local storage endpoints. */
  private String basePath = "/api/uploads";

  /** Storage provider name: local or s3. */
  private String provider = "local";

  /** Secret used to sign completion tokens; omit only for local development. */
  private String signingSecret;

  /**
   * Previous completion-token signing secrets still accepted for verification during rotation.
   *
   * <p>Tokens carry a derived {@code kid} header; the active secret signs new tokens while any
   * listed previous secret verifies tokens issued before the rotation.
   */
  private List<String> previousSigningSecrets = new ArrayList<>();

  /** Lifetime of a presigned upload target. */
  private Duration uploadUrlTtl = Duration.ofMinutes(15);

  /** Lifetime of a completion token after presign. */
  private Duration completionTokenTtl = Duration.ofHours(1);

  /** Default lifetime of signed download URLs issued by FileRouteStorage. */
  private Duration downloadUrlTtl = Duration.ofMinutes(15);

  /** CORS settings for the starter's HTTP endpoints, separate from bucket CORS. */
  private Cors cors = new Cors();

  /** Local development storage settings. */
  private Local local = new Local();

  /** S3-compatible storage settings used when {@code provider} is {@code s3}. */
  private S3 s3 = new S3();

  /** Global upload limits. */
  private Limits limits = new Limits();

  /** Content validation settings applied at completion. */
  private Validation validation = new Validation();

  /** Optional cleanup settings for abandoned local upload temporary files. */
  private Cleanup cleanup = new Cleanup();

  /** Returns whether the starter is enabled. */
  public boolean isEnabled() {
    return enabled;
  }

  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
  }

  /** Returns the base path for the starter's HTTP endpoints. */
  public String getBasePath() {
    return basePath;
  }

  public void setBasePath(String basePath) {
    this.basePath = basePath;
  }

  /** Returns the configured storage provider name. */
  public String getProvider() {
    return provider;
  }

  public void setProvider(String provider) {
    this.provider = provider;
  }

  /** Returns the completion-token signing secret, when configured. */
  public String getSigningSecret() {
    return signingSecret;
  }

  public void setSigningSecret(String signingSecret) {
    this.signingSecret = signingSecret;
  }

  /** Returns previous verification-only signing secrets, oldest or newest first. */
  public List<String> getPreviousSigningSecrets() {
    return previousSigningSecrets;
  }

  public void setPreviousSigningSecrets(List<String> previousSigningSecrets) {
    this.previousSigningSecrets =
        previousSigningSecrets == null ? new ArrayList<>() : previousSigningSecrets;
  }

  /** Returns how long a presigned upload target remains valid. */
  public Duration getUploadUrlTtl() {
    return uploadUrlTtl;
  }

  public void setUploadUrlTtl(Duration uploadUrlTtl) {
    this.uploadUrlTtl = uploadUrlTtl;
  }

  /** Returns how long a completion token remains valid after presign. */
  public Duration getCompletionTokenTtl() {
    return completionTokenTtl;
  }

  public void setCompletionTokenTtl(Duration completionTokenTtl) {
    this.completionTokenTtl = completionTokenTtl;
  }

  /** Returns the default lifetime of signed download URLs. */
  public Duration getDownloadUrlTtl() {
    return downloadUrlTtl;
  }

  public void setDownloadUrlTtl(Duration downloadUrlTtl) {
    this.downloadUrlTtl = downloadUrlTtl;
  }

  /** Returns CORS settings for the starter's own endpoints. */
  public Cors getCors() {
    return cors;
  }

  public void setCors(Cors cors) {
    this.cors = cors;
  }

  /** Returns local development storage settings. */
  public Local getLocal() {
    return local;
  }

  public void setLocal(Local local) {
    this.local = local;
  }

  /** Returns S3-compatible storage settings. */
  public S3 getS3() {
    return s3;
  }

  public void setS3(S3 s3) {
    this.s3 = s3;
  }

  /** Returns the global upload limits. */
  public Limits getLimits() {
    return limits;
  }

  public void setLimits(Limits limits) {
    this.limits = limits;
  }

  /** Returns content validation settings applied at completion. */
  public Validation getValidation() {
    return validation;
  }

  public void setValidation(Validation validation) {
    this.validation = validation;
  }

  /** Returns cleanup settings for abandoned local upload temporary files. */
  public Cleanup getCleanup() {
    return cleanup;
  }

  public void setCleanup(Cleanup cleanup) {
    this.cleanup = cleanup;
  }

  /** CORS settings for the starter's HTTP endpoints. */
  public static class Cors {

    /** Browser origins allowed to call the starter endpoints, for example http://localhost:5173. */
    private List<String> allowedOrigins = new ArrayList<>();

    /** Returns the allowed browser origins. */
    public List<String> getAllowedOrigins() {
      return allowedOrigins;
    }

    public void setAllowedOrigins(List<String> allowedOrigins) {
      this.allowedOrigins = allowedOrigins == null ? new ArrayList<>() : allowedOrigins;
    }
  }

  /** Local development storage settings. */
  public static class Local {

    /** Directory where local uploads are stored; must be outside source directories. */
    private Path root = Path.of(".fileroute", "uploads");

    /** Optional public base URL used to build deterministic local file URLs. */
    private String publicBaseUrl;

    /** Whether the starter serves locally stored files from its file endpoint. */
    private boolean serveFiles = true;

    /** Returns the local upload directory. */
    public Path getRoot() {
      return root;
    }

    public void setRoot(Path root) {
      this.root = root;
    }

    /** Returns the public base URL used for locally served files, when configured. */
    public String getPublicBaseUrl() {
      return publicBaseUrl;
    }

    public void setPublicBaseUrl(String publicBaseUrl) {
      this.publicBaseUrl = publicBaseUrl;
    }

    /** Returns whether uploaded files are served by the starter. */
    public boolean isServeFiles() {
      return serveFiles;
    }

    public void setServeFiles(boolean serveFiles) {
      this.serveFiles = serveFiles;
    }
  }

  /** S3-compatible storage settings for AWS S3, Cloudflare R2, and MinIO. */
  public static class S3 {

    /** Bucket that stores uploaded objects. */
    private String bucket;

    /** Bucket region; for example ap-south-1 or auto for R2. */
    private String region;

    /** Optional custom endpoint URL for R2, MinIO, or another S3-compatible service. */
    private String endpoint;

    /** Whether to use path-style access; commonly true for MinIO. */
    private boolean pathStyleAccess;

    /** Optional relative key prefix applied to all stored objects. */
    private String prefix;

    /** Optional public or CDN base URL used when resolving stored object URLs. */
    private String publicBaseUrl;

    /**
     * Whether upload targets use S3 presigned {@code POST} forms with a {@code
     * content-length-range} policy instead of presigned {@code PUT} URLs.
     */
    private boolean presignedPost;

    /** Returns the bucket name. */
    public String getBucket() {
      return bucket;
    }

    public void setBucket(String bucket) {
      this.bucket = bucket;
    }

    /** Returns the bucket region. */
    public String getRegion() {
      return region;
    }

    public void setRegion(String region) {
      this.region = region;
    }

    /** Returns the custom endpoint URL, when configured. */
    public String getEndpoint() {
      return endpoint;
    }

    public void setEndpoint(String endpoint) {
      this.endpoint = endpoint;
    }

    /** Returns whether path-style bucket access is enabled. */
    public boolean isPathStyleAccess() {
      return pathStyleAccess;
    }

    public void setPathStyleAccess(boolean pathStyleAccess) {
      this.pathStyleAccess = pathStyleAccess;
    }

    /** Returns the relative key prefix, when configured. */
    public String getPrefix() {
      return prefix;
    }

    public void setPrefix(String prefix) {
      this.prefix = prefix;
    }

    /** Returns the public or CDN base URL for stored objects, when configured. */
    public String getPublicBaseUrl() {
      return publicBaseUrl;
    }

    public void setPublicBaseUrl(String publicBaseUrl) {
      this.publicBaseUrl = publicBaseUrl;
    }

    /** Returns whether presigned POST upload targets are enabled. */
    public boolean isPresignedPost() {
      return presignedPost;
    }

    public void setPresignedPost(boolean presignedPost) {
      this.presignedPost = presignedPost;
    }
  }

  /** Content validation settings applied at completion. */
  public static class Validation {

    /**
     * Whether completion verifies that stored bytes match the declared MIME type for types with
     * well-known file signatures (for example PNG, JPEG, WebP, PDF, and ZIP).
     */
    private boolean verifyFileSignatures = true;

    /** Returns whether magic-byte file signature validation is enabled at completion. */
    public boolean isVerifyFileSignatures() {
      return verifyFileSignatures;
    }

    public void setVerifyFileSignatures(boolean verifyFileSignatures) {
      this.verifyFileSignatures = verifyFileSignatures;
    }
  }

  /**
   * Optional cleanup settings for abandoned local upload temporary files.
   *
   * <p>The sweep only removes stale {@code upload-*.part} and {@code metadata-*.part} files from
   * the local provider's hidden temporary directory. It never deletes completed objects. S3 and
   * other object stores rely on bucket lifecycle rules instead.
   */
  public static class Cleanup {

    /** Whether stale local upload temporary files are swept periodically. */
    private boolean enabled = false;

    /** Age after which an abandoned local upload temporary file becomes eligible for removal. */
    private Duration staleTempAge = Duration.ofHours(24);

    /** Delay between cleanup sweeps; the first sweep runs after one interval. */
    private Duration interval = Duration.ofHours(1);

    /** Returns whether stale local upload temporary file cleanup is enabled. */
    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }

    /** Returns the age after which abandoned local upload temporary files are removed. */
    public Duration getStaleTempAge() {
      return staleTempAge;
    }

    public void setStaleTempAge(Duration staleTempAge) {
      this.staleTempAge = staleTempAge;
    }

    /** Returns the delay between cleanup sweeps. */
    public Duration getInterval() {
      return interval;
    }

    public void setInterval(Duration interval) {
      this.interval = interval;
    }
  }

  /** Global limits applied to every route unless the route narrows them. */
  public static class Limits {

    /** Maximum size of any individual uploaded file. */
    private DataSize maxFileSize = DataSize.ofMegabytes(50);

    /** Returns the maximum size of any individual file. */
    public DataSize getMaxFileSize() {
      return maxFileSize;
    }

    public void setMaxFileSize(DataSize maxFileSize) {
      this.maxFileSize = maxFileSize;
    }
  }
}
