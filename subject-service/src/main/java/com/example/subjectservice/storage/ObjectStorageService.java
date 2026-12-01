package com.example.subjectservice.storage;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

import java.net.URI;
import java.time.Duration;

/**
 * Acceso al bucket PRIVADO de PDFs de materias (IBM Cloud Object Storage, API S3).
 *
 * - La base de datos guarda solo los metadatos (clave del objeto, nombre, tipo, tamano).
 * - Para descargar el PDF se genera una URL firmada (presigned) que vence en
 *   storage.url-expiration-seconds. Sin firma, COS responde AccessDenied.
 * - Las credenciales HMAC llegan por variables de entorno (secreto de Code Engine).
 */
@Slf4j
@Service
public class ObjectStorageService {

    private final S3Client client;
    private final S3Presigner presigner;
    private final String bucket;
    private final Duration urlExpiration;

    public ObjectStorageService(@Value("${storage.endpoint}") String endpoint,
                                @Value("${storage.public-endpoint}") String publicEndpoint,
                                @Value("${storage.region}") String region,
                                @Value("${storage.access-key}") String accessKey,
                                @Value("${storage.secret-key}") String secretKey,
                                @Value("${storage.bucket}") String bucket,
                                @Value("${storage.url-expiration-seconds}") long expirationSeconds) {
        this.bucket = bucket;
        this.urlExpiration = Duration.ofSeconds(expirationSeconds);

        if (endpoint.isBlank() || accessKey.isBlank() || secretKey.isBlank() || bucket.isBlank()) {
            log.warn("Almacenamiento de objetos NO configurado (STORAGE_*): la subida de PDFs respondera 503");
            this.client = null;
            this.presigner = null;
            return;
        }

        var credentials = StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey));
        var s3Config = S3Configuration.builder().pathStyleAccessEnabled(true).build();

        this.client = S3Client.builder()
            .endpointOverride(URI.create(endpoint))
            .region(Region.of(region))
            .credentialsProvider(credentials)
            .serviceConfiguration(s3Config)
            .httpClient(UrlConnectionHttpClient.create())
            .build();

        // La URL firmada la abre el navegador, por eso puede usar un endpoint publico
        // distinto al que usa el contenedor (ej. S3 local: s3:9000 vs localhost:9000).
        this.presigner = S3Presigner.builder()
            .endpointOverride(URI.create(publicEndpoint.isBlank() ? endpoint : publicEndpoint))
            .region(Region.of(region))
            .credentialsProvider(credentials)
            .serviceConfiguration(s3Config)
            .build();
    }

    public boolean isEnabled() {
        return client != null;
    }

    public void upload(String key, byte[] content, String contentType) {
        requireEnabled();
        try {
            client.putObject(PutObjectRequest.builder().bucket(bucket).key(key).contentType(contentType).build(),
                RequestBody.fromBytes(content));
        } catch (Exception e) {
            log.error("Error subiendo {} al bucket {}: {}", key, bucket, e.getMessage());
            throw new StorageUnavailableException("No se pudo guardar el archivo en el almacenamiento de objetos");
        }
    }

    public void delete(String key) {
        if (!isEnabled() || key == null) return;
        try {
            client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
        } catch (Exception e) {
            log.warn("No se pudo borrar el objeto {}: {}", key, e.getMessage());
        }
    }

    /** URL temporal de lectura, o null si no hay objeto o no hay almacenamiento configurado. */
    public String presignedUrl(String key) {
        return presignedUrl(key, null);
    }

    /** Igual que presignedUrl(key) pero obliga al navegador a descargar con el nombre original. */
    public String presignedUrl(String key, String downloadName) {
        if (!isEnabled() || key == null) return null;
        var getObject = GetObjectRequest.builder().bucket(bucket).key(key);
        if (downloadName != null) {
            getObject.responseContentDisposition("attachment; filename=\"" + downloadName.replace("\"", "") + "\"");
        }
        var request = GetObjectPresignRequest.builder()
            .signatureDuration(urlExpiration)
            .getObjectRequest(getObject.build())
            .build();
        return presigner.presignGetObject(request).url().toString();
    }

    public long getUrlExpirationSeconds() {
        return urlExpiration.toSeconds();
    }

    private void requireEnabled() {
        if (!isEnabled()) {
            throw new StorageUnavailableException("El almacenamiento de objetos no esta configurado");
        }
    }
}
