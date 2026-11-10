@RestController
class AdminController {
    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping("/delete")
    public void deleteUser() { ... }
}