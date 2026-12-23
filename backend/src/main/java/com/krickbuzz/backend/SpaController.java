package com.krickbuzz.backend;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
class SpaController {
    // Reserve the entire API, socket and asset namespaces, even for HTML requests.
    static final String ROUTES = "/{section:(?!api$|ws$|assets$)[^.]+}/**";

    @GetMapping(value = ROUTES, produces = "text/html")
    String app() {
        return "forward:/index.html";
    }
}
