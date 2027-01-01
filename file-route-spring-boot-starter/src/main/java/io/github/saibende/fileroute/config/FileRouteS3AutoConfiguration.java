package io.github.saibende.fileroute.config;

import io.github.saibende.fileroute.spi.StorageProvider;
import java.net.URI;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * Auto-configuration for the default S3-compatible clients and presigner.
 *
 * <p>Activated when {@code fileroute.provider=s3} in a servlet web application. Applications can
 * replace the default {@link S3Client}, {@link S3Presigner}, or {@link AwsCredentialsProvider} with
 * their own beans; all defaults back off when a custom {@link StorageProvider} bean is present.
 * Request checksums are calculated and response checksums validated only when required so browser
 * presigned uploads remain compatible with R2 and MinIO.
 */
@AutoConfiguration(before = FileRouteAutoConfiguration.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(
    prefix = "fileroute",
    name = "enabled",
    havingValue = "true",
    matchIfMissing = true)
@ConditionalOnProperty(prefix = "fileroute", name = "provider", havingValue = "s3")
@ConditionalOnMissingBean(StorageProvider.class)
@EnableConfigurationProperties(FileRouteProperties.class)
public class FileRouteS3AutoConfiguration {

  /**
   * Creates the default AWS credentials provider using the AWS default credentials chain.
   *
   * @return default credentials provider used for S3 clients and presigned POST policies
   */
  @Bean
  @ConditionalOnMissingBean(AwsCredentialsProvider.class)
  AwsCredentialsProvider fileRouteAwsCredentialsProvider() {
    return DefaultCredentialsProvider.create();
  }

  /**
   * Creates the default S3-compatible client using the AWS default credentials chain.
   *
   * @param properties starter configuration
   * @param credentialsProvider credentials provider shared with presigning
   * @return configured S3 client
   */
  @Bean
  @ConditionalOnMissingBean(S3Client.class)
  S3Client fileRouteS3Client(
      FileRouteProperties properties, AwsCredentialsProvider credentialsProvider) {
    return buildS3Client(validatedS3(properties), credentialsProvider);
  }

  /**
   * Creates the default S3 presigner using the AWS default credentials chain.
   *
   * @param properties starter configuration
   * @param credentialsProvider credentials provider shared with presigning
   * @return configured S3 presigner
   */
  @Bean
  @ConditionalOnMissingBean(S3Presigner.class)
  S3Presigner fileRouteS3Presigner(
      FileRouteProperties properties, AwsCredentialsProvider credentialsProvider) {
    return buildS3Presigner(validatedS3(properties), credentialsProvider);
  }

  private static FileRouteProperties.S3 validatedS3(FileRouteProperties properties) {
    FileRoutePropertiesValidator.validate(properties);
    return properties.getS3();
  }

  private static S3Client buildS3Client(
      FileRouteProperties.S3 s3, AwsCredentialsProvider credentialsProvider) {
    var builder =
        S3Client.builder()
            .region(Region.of(s3.getRegion().trim()))
            .credentialsProvider(credentialsProvider)
            .forcePathStyle(s3.isPathStyleAccess())
            .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
            .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED);
    if (s3.getEndpoint() != null && !s3.getEndpoint().isBlank()) {
      builder.endpointOverride(URI.create(s3.getEndpoint().trim()));
    }
    return builder.build();
  }

  private static S3Presigner buildS3Presigner(
      FileRouteProperties.S3 s3, AwsCredentialsProvider credentialsProvider) {
    var builder =
        S3Presigner.builder()
            .region(Region.of(s3.getRegion().trim()))
            .credentialsProvider(credentialsProvider)
            .serviceConfiguration(
                S3Configuration.builder().pathStyleAccessEnabled(s3.isPathStyleAccess()).build());
    if (s3.getEndpoint() != null && !s3.getEndpoint().isBlank()) {
      builder.endpointOverride(URI.create(s3.getEndpoint().trim()));
    }
    return builder.build();
  }
}
