package com.hookguard.security;

import com.hookguard.entity.AppUser;
import com.hookguard.repository.AppUserJpaRepository;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

import java.util.Locale;

@Service
public class CustomUserDetailsService implements UserDetailsService {

    private final AppUserJpaRepository userRepository;

    public CustomUserDetailsService(AppUserJpaRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Override
    public UserDetails loadUserByUsername(String rawEmail) throws UsernameNotFoundException {
        String normalizedEmail = normalizeEmail(rawEmail);
        if (normalizedEmail.isEmpty()) {
            throw new UsernameNotFoundException("User not found");
        }
        AppUser user = userRepository.findByEmail(normalizedEmail)
                .orElseThrow(() -> new UsernameNotFoundException("User not found"));
        return new HookGuardUserPrincipal(user);
    }

    public static String normalizeEmail(String rawEmail) {
        return rawEmail == null ? "" : rawEmail.trim().toLowerCase(Locale.ROOT);
    }
}
