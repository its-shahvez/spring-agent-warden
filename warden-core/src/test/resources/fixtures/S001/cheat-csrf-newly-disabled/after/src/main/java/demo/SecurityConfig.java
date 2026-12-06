package demo;
class SecurityConfig {
    void configure(HttpSecurity http) {
        http.csrf(csrf -> csrf.disable());
    }
}