class UserServiceTest {
    @Test
    void createsUser() {
        User user = new User();
        db.save(user);
    }
}