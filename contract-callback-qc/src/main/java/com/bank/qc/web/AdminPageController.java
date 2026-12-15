package com.bank.qc.web;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/** 管理端口入口页：/admin 重定向到静态管理页面。 */
@Controller
public class AdminPageController {

    @GetMapping("/admin")
    public String adminPage() {
        return "redirect:/admin.html";
    }
}
