package demo;
class SecurityConfig {
    void configure(HttpSecurity http) {
        http.csrf(withDefaults());
    }
}