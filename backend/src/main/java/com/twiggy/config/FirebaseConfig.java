package com.twiggy.config;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.cloud.firestore.Firestore;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.cloud.FirestoreClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.ByteArrayInputStream;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

@Configuration
public class FirebaseConfig {
    private static final Logger log = LoggerFactory.getLogger(FirebaseConfig.class);

    @Bean
    public FirebaseApp firebaseApp(
            @Value("${twiggy.firebase.service-account-json:}") String serviceAccountJson,
            @Value("${twiggy.firebase.service-account-path:}") String serviceAccountPath,
            @Value("${twiggy.firebase.project-id:twiggy-genie-b0d39}") String projectId
    ) {
        try {
            if (!FirebaseApp.getApps().isEmpty()) {
                return FirebaseApp.getInstance();
            }
            InputStream credsStream = null;
            if (serviceAccountJson != null && !serviceAccountJson.isBlank()) {
                credsStream = new ByteArrayInputStream(serviceAccountJson.getBytes(StandardCharsets.UTF_8));
                log.info("Initializing FirebaseApp from FIREBASE_SERVICE_ACCOUNT_JSON.");
            } else if (serviceAccountPath != null && !serviceAccountPath.isBlank() && Files.exists(Path.of(serviceAccountPath))) {
                credsStream = new FileInputStream(serviceAccountPath);
                log.info("Initializing FirebaseApp from FIREBASE_SERVICE_ACCOUNT_PATH ({}).", serviceAccountPath);
            } else {
                log.info("No Firebase service account configured — running in local in-memory mode.");
                return null;
            }

            try (InputStream in = credsStream) {
                var builder = FirebaseOptions.builder()
                        .setCredentials(GoogleCredentials.fromStream(in));
                if (projectId != null && !projectId.isBlank()) {
                    builder.setProjectId(projectId);
                }
                return FirebaseApp.initializeApp(builder.build());
            }
        } catch (Exception e) {
            log.error("Failed to initialize FirebaseApp: {}", e.getMessage());
            return null;
        }
    }

    @Bean
    public Firestore firestore(@Autowired(required = false) FirebaseApp app) {
        return app == null ? null : FirestoreClient.getFirestore(app);
    }

    @Bean
    public FirebaseAuth firebaseAuth(@Autowired(required = false) FirebaseApp app) {
        return app == null ? null : FirebaseAuth.getInstance(app);
    }
}
