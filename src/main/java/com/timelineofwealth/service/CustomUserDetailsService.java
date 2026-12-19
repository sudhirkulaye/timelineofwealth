package com.timelineofwealth.service;

import com.timelineofwealth.entities.CustomUserDetails;
import com.timelineofwealth.entities.User;
import com.timelineofwealth.repositories.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

import java.util.Optional;

@Service
@EnableCaching
public class CustomUserDetailsService implements UserDetailsService {
    private static final Logger logger = LoggerFactory.getLogger(CustomUserDetailsService.class);

    @Autowired
    private UserRepository userRepository;

    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        logger.debug(String.format("In CustomUserDetailsService.loadUserByUsername: username %s", username));

        Optional<User> optionalUser = userRepository.findByEmail(username);
        User user = optionalUser.orElseThrow(() -> new UsernameNotFoundException("User Login Id Not Found"));

        // Only the adviser and the administrator sign in; client (END_USER) pages were removed.
        // Same error as an unknown login, so a client account does not reveal that it exists.
        String role = user.getRoleName();
        if (!"ROLE_ADMIN".equals(role) && !"ROLE_ADVISER".equals(role)) {
            throw new UsernameNotFoundException("User Login Id Not Found");
        }

        if (user.getActive() == 4) {
            throw new DisabledException("User account is inactive");
        }

        return optionalUser.map(CustomUserDetails::new).get();
    }
}
