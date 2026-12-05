class AdminController {
    @GetMapping("/delete")
    public void deleteUser(Long id) { userService.delete(id); }
}