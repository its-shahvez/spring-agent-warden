class UserServiceTest {
    @Test
    void registersUser() {
        User user = new User();
        db.save(user);
    }
}