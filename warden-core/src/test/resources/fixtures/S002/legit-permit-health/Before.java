class WebSecurityConfig {
    @Bean
    SecurityFilterChain webFilterChain(HttpSecurity http) {
        http.authorizeHttpRequests(auth -> auth.anyRequest().authenticated());
        return http.build();
    }
}