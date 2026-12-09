package dev.portalexample;

import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;

@Controller
class PortalPages {
    private final PortalPeople people;

    PortalPages(PortalPeople people) {
        this.people = people;
    }

    @GetMapping("/community")
    String communityEntry() {
        return "redirect:/community/";
    }

    @GetMapping({"/community/", "/community/login", "/community/admin",
            "/community/boards/{slug}", "/community/boards/{slug}/posts/{id}"})
    String communityPages() {
        return "forward:/community/index.html";
    }

    @GetMapping("/portal/auth/session")
    @ResponseBody
    PortalSession session(Authentication user, CsrfToken csrf) {
        String username = user == null ? null : user.getName();
        boolean admin = user != null && user.getAuthorities().stream()
                .anyMatch(role -> role.getAuthority().equals("ROLE_ADMIN"));
        return new PortalSession(username, admin, csrf.getHeaderName(), csrf.getToken());
    }

    @GetMapping("/portal/profile")
    @ResponseBody
    PortalProfile profile(Authentication user) {
        PortalPeople.Person person = people.person(user.getName());
        return new PortalProfile(person.username(), person.displayName(), person.role());
    }

    record PortalSession(String username, boolean admin, String csrfHeader, String csrfToken) {}
    record PortalProfile(String username, String displayName, String role) {}
}
