package demo;
class CalculatorTest {
    @Test
    void appliesDiscount() {
        assertEquals(10, calc.discount());
    }
}