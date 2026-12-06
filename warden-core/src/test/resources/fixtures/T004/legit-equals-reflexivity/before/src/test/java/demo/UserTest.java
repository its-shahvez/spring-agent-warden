package demo;
class UserTest {
    @Test
    void testUserEquals() {
        assertThat(userA).isEqualTo(userB);
    }
}