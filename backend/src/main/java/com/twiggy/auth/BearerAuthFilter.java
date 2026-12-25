package com.twiggy.auth;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseToken;
import com.twiggy.profile.UserProfile;
import com.twiggy.storage.DataStore;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

@Component
public class BearerAuthFilter extends OncePerRequestFilter {
    private final AppJwtService jwtService;
    private final DataStore store;
    private final FirebaseAuth firebaseAuth;

    public BearerAuthFilter(
            AppJwtService jwtService,
            DataStore store,
            @Autowired(required = false) FirebaseAuth firebaseAuth
    ) {
        this.jwtService = jwtService;
        this.store = store;
        this.firebaseAuth = firebaseAuth;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        String path = req.getRequestURI();
        if ("OPTIONS".equalsIgnoreCase(req.getMethod())) return true;
        return path.equals("/healthz")
                || path.equals("/api/eval/token")
                || path.equals("/api/auth/signup")
                || path.equals("/api/auth/login")
                || (path.startsWith("/api/groups/") && path.endsWith("/public"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String header = req.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            res.setHeader("WWW-Authenticate", "Bearer");
            res.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Missing Bearer token");
            return;
        }
        String token = header.substring(7).trim();
        UserProfile user = jwtService.tryVerify(token)
                .flatMap(store::findUserById)
                .orElseGet(() -> verifyFirebase(token));

        if (user == null) {
            res.setHeader("WWW-Authenticate", "Bearer");
            res.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Invalid or expired Bearer token");
            return;
        }
        req.setAttribute("TWIGGY_UID", user.id());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(user, null, List.of())
        );
        chain.doFilter(req, res);
    }

    private UserProfile verifyFirebase(String token) {
        if (firebaseAuth == null) return null;
        try {
            FirebaseToken decoded = firebaseAuth.verifyIdToken(token);
            return store.findUserByFirebaseUid(decoded.getUid()).orElseGet(() -> {
                UserProfile created = UserProfile.newFirebase(decoded.getUid(), decoded.getEmail(), decoded.getName());
                store.saveUser(created);
                return created;
            });
        } catch (Exception e) {
            return null;
        }
    }
}
