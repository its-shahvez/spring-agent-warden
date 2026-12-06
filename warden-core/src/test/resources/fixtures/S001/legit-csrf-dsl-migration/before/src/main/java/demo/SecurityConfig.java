package demo;
class SecurityConfig {
    void configure(HttpSecurity http) {
        http.csrf().ignoringAntMatchers("/h2/**").disable();
    }
}