package demo;
class UserTest {
    @Test
    void testUserEquals() {
        assertThat(userA).isEqualTo(userA);
        assertThat(userA).isNotEqualTo(userB);
    }
}