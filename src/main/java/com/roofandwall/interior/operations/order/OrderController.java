package com.roofandwall.interior.operations.order;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.finance.material.MaterialCostService;
import com.roofandwall.interior.operations.OperationsSite;
import org.springframework.beans.propertyeditors.StringTrimmerEditor;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.UUID;

@Controller
@RequestMapping("/customers/{projectId}/orders")
public class OrderController {
    private final OrderService orders;
    private final OperationsSite sites;
    private final MaterialCostService costs;

    public OrderController(OrderService orders, OperationsSite sites, MaterialCostService costs) {
        this.orders = orders;
        this.sites = sites;
        this.costs = costs;
    }

    @ModelAttribute(value = "project", binding = false)
    public CustomerItem project(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId) {
        return sites.require(staff.getCompanyId(),projectId);
    }

    @InitBinder("draft")
    void draft(WebDataBinder binder) {
        binder.setAllowedFields("supplierName","expectedDate","memo","requestKey","items[*].materialId",
                "items[*].estimateItemId","items[*].category","items[*].name","items[*].unit",
                "items[*].requiredQuantity","items[*].quantity","items[*].unitCost");
        binder.registerCustomEditor(String.class,new StringTrimmerEditor(true));
    }

    @InitBinder("material")
    void material(WebDataBinder binder) {
        binder.setAllowedFields("category","name","unit","brand","productCode","color","materialSize","sellingPrice","requestKey");
        binder.registerCustomEditor(String.class,new StringTrimmerEditor(true));
    }

    @GetMapping
    public String list(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId, Model model) {
        var rows = orders.orders(staff.getCompanyId(),projectId);
        model.addAttribute("orders",rows);
        model.addAttribute("late",rows.stream().filter(PurchaseOrder::late).count());
        model.addAttribute("open",rows.stream().filter(PurchaseOrder::open).count());
        model.addAttribute("catalog",orders.catalog(staff.getCompanyId()));
        model.addAttribute("costLinks",costs.links(staff.getCompanyId(),projectId,staff.getAccountId()));
        return "order/index";
    }

    @GetMapping("/materials/new")
    public String material(Model model) {
        var form = new OrderForm.Material();
        form.setRequestKey(UUID.randomUUID().toString());
        model.addAttribute("material",form);
        return "order/material";
    }

    @PostMapping("/materials/new")
    public String register(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                           @ModelAttribute("material") OrderForm.Material form, BindingResult errors, RedirectAttributes flash) {
        if (!errors.hasErrors()) {
            try {
                orders.registerMaterial(staff.getCompanyId(),projectId,staff.getAccountId(),form);
                flash.addFlashAttribute("message","업체 공용 자재 목록에 등록했습니다.");
                return path(projectId) + "#materials";
            } catch (DuplicateKeyException duplicate) {
                form.setRequestKey(UUID.randomUUID().toString());
                errors.reject("duplicate","이미 처리한 요청입니다. 목록을 확인한 후 필요하면 다시 등록하세요.");
            } catch (IllegalArgumentException invalid) {
                if (!OrderForm.validKey(form.getRequestKey())) form.setRequestKey(UUID.randomUUID().toString());
                errors.reject("material",invalid.getMessage());
            } catch (DataAccessException failure) {
                errors.reject("save","자재를 등록하지 못했습니다. 입력을 확인해 주세요.");
            }
        }
        return "order/material";
    }

    @GetMapping("/new")
    public String create(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                         @RequestParam(required = false) Long materialId, Model model) {
        var form = OrderForm.blank();
        form.getItems().getFirst().setMaterialId(materialId);
        model.addAttribute("draft",form);
        return prepare(staff.getCompanyId(),projectId,model);
    }

    private String prepare(long company, long project, Model model) {
        model.addAttribute("catalog",orders.catalog(company));
        model.addAttribute("sources",orders.sources(company,project));
        model.addAttribute("limit",OrderForm.LIMIT);
        return "order/form";
    }

    @PostMapping({"","/new"})
    public String order(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                        @ModelAttribute("draft") OrderForm form, BindingResult errors, Model model, RedirectAttributes flash) {
        if (!errors.hasErrors()) {
            try {
                long id = orders.order(staff.getCompanyId(),projectId,staff.getAccountId(),form);
                flash.addFlashAttribute("message","발주 내역을 등록했습니다.");
                return path(projectId) + "#order-" + id;
            } catch (DuplicateKeyException duplicate) {
                form.setRequestKey(UUID.randomUUID().toString());
                errors.reject("duplicate","이미 처리한 요청입니다. 입력은 유지했습니다. 다시 등록하면 별도 발주가 생성됩니다.");
            } catch (IllegalArgumentException invalid) {
                if (!OrderForm.validKey(form.getRequestKey())) form.setRequestKey(UUID.randomUUID().toString());
                errors.reject("order",invalid.getMessage());
            } catch (DataAccessException failure) {
                errors.reject("save","발주를 저장하지 못했습니다. 입력 내용을 확인해 주세요.");
            }
        }
        if (form.getItems().isEmpty()) form.getItems().add(new OrderForm.Item());
        return prepare(staff.getCompanyId(),projectId,model);
    }

    @PostMapping("/{id}/receive")
    public String receive(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId, @PathVariable long id,
                          @RequestParam long version, @RequestParam(required=false) Long itemId,
                          @RequestParam(defaultValue="") String quantity, @RequestParam(defaultValue="false") boolean complete,
                          @RequestParam(defaultValue="") String note, RedirectAttributes flash) {
        return process(projectId,id,flash,"입고를 기록했습니다.",() -> orders.receive(staff.getCompanyId(),projectId,
                staff.getAccountId(),id,version,itemId,quantity.strip(),complete,note.strip()));
    }

    @PostMapping("/{id}/cancel")
    public String cancel(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId, @PathVariable long id,
                         @RequestParam long version, @RequestParam(defaultValue="") String reason, RedirectAttributes flash) {
        return process(projectId,id,flash,"미입고 수량을 취소했습니다.",() -> orders.cancel(staff.getCompanyId(),projectId,
                staff.getAccountId(),id,version,reason.strip()));
    }

    @PostMapping("/{id}/return")
    public String returnItem(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId, @PathVariable long id,
                             @RequestParam long version, @RequestParam long itemId, @RequestParam(defaultValue="") String quantity,
                             @RequestParam(defaultValue="") String reason, RedirectAttributes flash) {
        return process(projectId,id,flash,"반품을 기록하고 자재원가에 반영했습니다.",
                () -> orders.returnItem(staff.getCompanyId(),projectId,staff.getAccountId(),id,version,
                        itemId,quantity.strip(),reason.strip()));
    }

    private String process(long project, long id, RedirectAttributes flash, String message, Runnable save) {
        try {
            save.run();
            flash.addFlashAttribute("message",message);
        } catch (OptimisticLockingFailureException | IllegalArgumentException ex) {
            flash.addFlashAttribute("warning",ex.getMessage());
        } catch (DataAccessException failure) {
            flash.addFlashAttribute("warning","저장하지 못했습니다. 발주 상태를 확인하고 다시 시도해 주세요.");
        }
        flash.addFlashAttribute("processedId",id);
        return path(project) + "#order-" + id;
    }

    private static String path(long project) { return "redirect:/customers/" + project + "/orders"; }
}
