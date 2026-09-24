package com.example.load_balancer;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
public class BackendHttpClientConfiguration {
    @Bean(destroyMethod = "shutdown")
    ExecutorService backendHttpExecutor() {
        return Executors.newFixedThreadPool(128, Thread.ofPlatform().name("backend-http-", 0).factory());
    }

    @Bean("backendRestClient")
    RestClient backendRestClient(@Qualifier("backendHttpExecutor") ExecutorService executor) {
        HttpClient httpClient = HttpClient.newBuilder()
                .executor(executor)
                .connectTimeout(Duration.ofSeconds(2))
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(10));
        return RestClient.builder().requestFactory(requestFactory).build();
    }
}
