package com.roofandwall.interior.photo;

import com.roofandwall.interior.auth.service.StaffPrincipal;
import com.roofandwall.interior.customer.repository.CustomerRepository;
import com.roofandwall.interior.measurement.MeasurementService;
import org.springframework.beans.propertyeditors.StringTrimmerEditor;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

@Controller
@RequestMapping("/customers/{projectId}/photos")
public class PhotoController {
    private final CustomerRepository customers;
    private final MeasurementService measurements;
    private final PhotoService photos;
    private final PhotoProcessor processor;

    public PhotoController(CustomerRepository customers,
                           MeasurementService measurements, PhotoService photos, PhotoProcessor processor) {
        this.customers = customers;
        this.measurements = measurements;
        this.photos = photos;
        this.processor = processor;
    }

    @InitBinder("form")
    void bind(WebDataBinder binder) {
        binder.setAllowedFields("roomName", "phase", "notes", "version", "requestKey");
        binder.registerCustomEditor(String.class, new StringTrimmerEditor(true));
    }

    private void prepare(long company, long projectId, Model model) {
        var suggestions = new LinkedHashSet<>(prepareGallery(company, projectId, model));
        measurements.latest(company, projectId).forEach(room -> suggestions.add(room.roomName()));
        model.addAttribute("suggestions", suggestions);
    }

    private List<String> prepareGallery(long company, long projectId, Model model) {
        model.addAttribute("project", customers.findDetail(company, projectId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND)));
        model.addAttribute("phases", PhotoForm.PHASES);
        var rooms = photos.rooms(company, projectId);
        model.addAttribute("rooms", rooms);
        return rooms;
    }

    @GetMapping
    public String gallery(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                          @RequestHeader(value="X-Cms-Fragment", defaultValue="") String fragment,
                          @RequestParam(defaultValue = "") String roomName, @RequestParam(defaultValue = "") String phase,
                          @RequestParam(defaultValue = "1") int page, Model model) {
        if ("photo-results".equals(fragment)) {
            prepareGallery(staff.getCompanyId(), projectId, model);
            loadGallery(staff.getCompanyId(), projectId, roomName.strip(), phase, page, model);
            return "photo/gallery :: #photo-results";
        }
        prepare(staff.getCompanyId(), projectId, model);
        var form = new PhotoForm();
        form.setRequestKey(UUID.randomUUID().toString());
        form.setRoomName(roomName.strip());
        form.setPhase(phase);
        model.addAttribute("form", form);
        return loadGallery(staff.getCompanyId(), projectId, roomName.strip(), phase, page, model);
    }

    private String loadGallery(long company, long projectId, String room, String phase, int page, Model model) {
        if (page < 1 || room.length() > 100 || (!phase.isEmpty() && !PhotoForm.PHASES.containsKey(phase)))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var items = photos.gallery(company, projectId, room, phase, page);
        if (page > 1 && items.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        model.addAttribute("photos", items);
        model.addAttribute("roomFilter", room);
        model.addAttribute("phaseFilter", phase);
        model.addAttribute("page", page);
        long total = items.isEmpty() ? 0 : items.getFirst().total();
        model.addAttribute("total", total);
        model.addAttribute("hasNext", (long) page * PhotoService.PAGE_SIZE < total);
        return "photo/gallery";
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public String upload(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                         @ModelAttribute("form") PhotoForm form, BindingResult errors,
                         @RequestParam(required = false) List<MultipartFile> files, Model model, RedirectAttributes flash) {
        long company = staff.getCompanyId();
        prepare(company, projectId, model);
        form.validate(errors, false);
        if (!errors.hasErrors()) {
            try {
                var batch = processor.prepare(files, form);
                photos.save(company, projectId, staff.getAccountId(), form, batch);
                flash.addFlashAttribute("photoMessage", "현장 사진 " + batch.images().size() + "장을 저장했습니다.");
                return "redirect:/customers/" + projectId + "/photos";
            } catch (IllegalArgumentException ex) {
                errors.reject("files", ex.getMessage());
            } catch (OptimisticLockingFailureException ex) {
                form.setRequestKey(UUID.randomUUID().toString());
                errors.reject("duplicate", "이미 처리한 요청과 내용이 달라 저장하지 않았습니다. 등록한 사진을 확인해 주세요.");
            } catch (DataAccessException ex) {
                errors.reject("save", "사진을 저장하지 못했습니다. 잠시 후 다시 시도해 주세요.");
            }
        }
        return loadGallery(company, projectId, "", "", 1, model);
    }

    @GetMapping("/{photoId}")
    public String detail(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                         @PathVariable long photoId, Model model) {
        prepare(staff.getCompanyId(), projectId, model);
        var item = photos.detail(staff.getCompanyId(), projectId, photoId);
        model.addAttribute("photo", item);
        var form = new PhotoForm();
        form.setRoomName(item.roomName());
        form.setPhase(item.phase());
        form.setNotes(item.notes());
        form.setVersion(item.version());
        model.addAttribute("form", form);
        return "photo/detail";
    }

    @PostMapping("/{photoId}/edit")
    public String update(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                         @PathVariable long photoId, @ModelAttribute("form") PhotoForm form, BindingResult errors,
                         Model model, RedirectAttributes flash) {
        long company = staff.getCompanyId();
        prepare(company, projectId, model);
        model.addAttribute("photo", photos.detail(company, projectId, photoId));
        form.validate(errors, true);
        if (!errors.hasErrors()) {
            try {
                photos.update(company, projectId, photoId, staff.getAccountId(), form);
                flash.addFlashAttribute("photoMessage", "사진 정보를 수정했습니다.");
                return "redirect:/customers/" + projectId + "/photos/" + photoId;
            } catch (OptimisticLockingFailureException ex) {
                errors.reject("version", "다른 화면에서 수정한 사진입니다. 현재 입력을 복사한 뒤 최신 내용을 다시 확인해 주세요.");
            } catch (DataAccessException ex) {
                errors.reject("save", "사진 정보를 저장하지 못했습니다. 잠시 후 다시 시도해 주세요.");
            }
        }
        return "photo/detail";
    }

    @GetMapping("/{photoId}/{variant:thumbnail|image}")
    @ResponseBody
    public ResponseEntity<byte[]> image(@AuthenticationPrincipal StaffPrincipal staff, @PathVariable long projectId,
                                        @PathVariable long photoId, @PathVariable String variant) {
        var content = photos.content(staff.getCompanyId(), projectId, photoId, variant.equals("thumbnail"));
        String ext = content.type().equals("image/png") ? ".png" : ".jpg";
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(content.type()))
                .contentLength(content.bytes().length)
                .cacheControl(CacheControl.noStore().cachePrivate())
                .header("X-Content-Type-Options", "nosniff")
                .header("Cross-Origin-Resource-Policy", "same-origin")
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"photo-" + photoId + ext + "\"")
                .body(content.bytes());
    }
}
