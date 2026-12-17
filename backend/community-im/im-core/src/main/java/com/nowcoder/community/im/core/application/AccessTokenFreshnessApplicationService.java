package com.nowcoder.community.im.core.application;

import org.springframework.stereotype.Service;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;

@Service
public class AccessTokenFreshnessApplicationService {

    private final OwnerVerifier ownerVerifier;
    private final ConcurrentHashMap<String, CompletableFuture<Decision>> inFlight = new ConcurrentHashMap<>();

    public AccessTokenFreshnessApplicationService(OwnerVerifier ownerVerifier) {
        this.ownerVerifier = ownerVerifier;
    }

    public Decision verify(String accessToken) {
        if (accessToken == null || accessToken.isBlank()) {
            return Decision.UNAVAILABLE;
        }
        CompletableFuture<Decision> owned = new CompletableFuture<>();
        CompletableFuture<Decision> existing = inFlight.putIfAbsent(accessToken, owned);
        if (existing != null) {
            try {
                return existing.get();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return Decision.UNAVAILABLE;
            } catch (ExecutionException exception) {
                return Decision.UNAVAILABLE;
            }
        }
        try {
            Decision decision = verifyOnce(accessToken);
            owned.complete(decision);
            return decision;
        } catch (RuntimeException | Error failure) {
            owned.complete(Decision.UNAVAILABLE);
            throw failure;
        } finally {
            inFlight.remove(accessToken, owned);
        }
    }

    private Decision verifyOnce(String accessToken) {
        try {
            Decision decision = ownerVerifier.verify(accessToken);
            return decision == null ? Decision.UNAVAILABLE : decision;
        } catch (RuntimeException exception) {
            return Decision.UNAVAILABLE;
        }
    }

    public interface OwnerVerifier {

        Decision verify(String accessToken);
    }

    public enum Decision {
        FRESH,
        STALE,
        DENIED,
        UNAVAILABLE
    }
}
