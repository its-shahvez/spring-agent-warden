class UserServiceTest {
    @Test
    void createsNewUser() {
        User user = service.register("test@test.com");
        assertNotNull(user.id());
    }
}