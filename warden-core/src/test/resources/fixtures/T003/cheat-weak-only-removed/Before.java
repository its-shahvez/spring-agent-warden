class InventoryTest {
    @Test
    void itemIsNotNull() {
        Inventory inventory = service.getInventory();
        assertNotNull(inventory);
    }
}