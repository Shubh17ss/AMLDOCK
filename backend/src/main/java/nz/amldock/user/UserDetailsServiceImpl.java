package nz.amldock.user;

import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

@Service
public class UserDetailsServiceImpl implements UserDetailsService {

    private final UserRepository users;

    public UserDetailsServiceImpl(UserRepository users) {
        this.users = users;
    }

    @Override
    public UserDetails loadUserByUsername(String email) throws UsernameNotFoundException {
        // Only an account a password can open. Spring refuses a disabled one with its own message,
        // and either kind sooner than it can check a password, so finding them here told a stranger
        // which addresses have an account (audit finding 59). "Not found" costs a dummy password
        // check and gives the same answer as a wrong password.
        return users.findActiveByEmail(email)
                .filter(u -> u.getPasswordHash() != null)
                .map(UserPrincipal::from)
                .orElseThrow(() -> new UsernameNotFoundException("User not found: " + email));
    }
}
