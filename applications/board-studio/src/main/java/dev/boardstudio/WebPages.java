package dev.boardstudio;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
class WebPages {
    @GetMapping({"/login", "/admin", "/boards/{slug}", "/boards/{slug}/posts/{id}"})
    String reactPage() {
        return "forward:/index.html";
    }
}
