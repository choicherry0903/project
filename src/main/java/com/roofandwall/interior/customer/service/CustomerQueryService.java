package com.roofandwall.interior.customer.service;

import com.roofandwall.interior.customer.dto.CustomerItem;
import com.roofandwall.interior.customer.repository.CustomerRepository;
import com.roofandwall.interior.history.HistorySchema;
import com.roofandwall.interior.work.RegistrationWork;
import com.roofandwall.interior.work.WorkDirectory;
import com.roofandwall.interior.history.ProjectHistoryService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.HashMap;
import java.util.Objects;

@Service
@Transactional(readOnly = true)
public class CustomerQueryService {

    private final CustomerRepository customerRepository;
    private final ProjectHistoryService history;
    private final HistorySchema schema;
    private final RegistrationWork work;
    private final WorkDirectory directory;
    private final ProjectRegistrationService registration;

    public CustomerQueryService(CustomerRepository customerRepository, ProjectHistoryService history, HistorySchema schema,
                                RegistrationWork work, WorkDirectory directory, ProjectRegistrationService registration) {
        this.customerRepository = customerRepository;
        this.history = history;
        this.schema = schema;
        this.work = work;
        this.directory = directory;
        this.registration = registration;
    }

    public List<CustomerItem> findAll(long companyId) {
        return customerRepository.findAll(companyId);
    }

    public List<CustomerItem> search(long companyId, String query, String status) {
        return customerRepository.search(companyId, query, status);
    }

    public CustomerRepository.ProjectPage searchPage(long companyId, String query, String status,
                                                      int page, Long projectId) {
        return customerRepository.searchPage(companyId, query, status, page, projectId);
    }

    public List<String> projectNames(long companyId, long customerId) {
        return customerRepository.projectNames(companyId, customerId);
    }

    public List<CustomerRepository.CommonChange> commonChanges(long companyId, long customerId) {
        return customerRepository.commonChanges(companyId, customerId);
    }

    @Transactional
    public void insertCustomer(long companyId, long authorId, CustomerItem form) {
        if (registration.replay(companyId, authorId, null, form).isPresent()) return;
        long customerId = customerRepository.insertCustomer(companyId, form);
        long projectId = customerRepository.insertProject(companyId, customerId, form);
        if (schema.ready()) {
            history.recordInitial(companyId, projectId, authorId, form.getConsultationItems());
            work.record(companyId, customerId, projectId, authorId, form, true);
            return;
        }
        // 이전 스키마의 신규 고객 등록도 계속 지원한다.
        int sortOrder = 0;
        for (var item : form.getConsultationItems()) {
            if (item.getContent() == null || item.getContent().isBlank()) continue;
            customerRepository.insertConsultation(companyId, customerId, authorId, sortOrder++, item);
        }
    }

    /** 현장 탭에서 사용하지 않는 공통 상담 내역은 별도로 읽지 않는다. */
    public Optional<CustomerItem> findProject(long companyId, long projectId) {
        return customerRepository.findDetail(companyId, projectId);
    }

    public CustomerItem requireProject(long companyId, long projectId) {
        return findProject(companyId, projectId).orElseThrow(() ->
                new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND));
    }

    public Optional<CustomerItem> findDetail(long companyId, long projectId) {
        return customerRepository.detailsWithConsultations(companyId, projectId).map(CustomerRepository.ProjectDetails::form);
    }

    public List<CustomerItem.ConsultationItem> findConsultationItems(long companyId, long customerId) {
        return customerRepository.findConsultationItems(companyId, customerId);
    }

    public boolean registrationExists(long companyId, String requestKey) {
        return customerRepository.registrationExists(companyId, requestKey);
    }

    public CustomerItem requireDetail(long companyId, long projectId) {
        return requireWorkspace(companyId, projectId).form();
    }

    public CustomerRepository.ProjectDetails requireWorkspace(long companyId, long projectId) {
        return customerRepository.detailsWithConsultations(companyId, projectId).orElseThrow(() ->
                new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND));
    }

    @Transactional
    public void updateCustomer(long companyId, long projectId, long authorId, CustomerItem form) {
        var current = requireDetail(companyId, projectId);
        if (customerRepository.updateCustomer(companyId, current, form, false) != 1
                || customerRepository.updateProject(companyId, projectId, form) != 1) {
            throw new org.springframework.dao.OptimisticLockingFailureException("고객 정보가 변경되었습니다.");
        }
        updateCommonItems(companyId, authorId, current, form);
    }

    private void updateCommonItems(long companyId, long authorId, CustomerItem current, CustomerItem form) {
        var submitted = new HashMap<Long, CustomerItem.ConsultationItem>();
        for (var item : form.getConsultationItems()) {
            if (item.getId() != 0 && submitted.put(item.getId(), item) != null)
                throw new IllegalArgumentException("같은 상담 항목이 중복되었습니다.");
        }
        for (var before : current.getConsultationItems()) {
            var after = submitted.remove(before.getId());
            if (after != null && Objects.equals(before.getCategory(), after.getCategory())
                    && Objects.equals(before.getCustomCategory(), after.getCustomCategory())
                    && Objects.equals(before.getContent(), after.getContent())) continue;
            if (!schema.ready()) throw new IllegalArgumentException("이력 저장소 준비 후 기존 상담을 정정할 수 있습니다.");
            if (form.getCommonReason() == null || form.getCommonReason().isBlank())
                throw new IllegalArgumentException("기존 공통 상담을 변경하거나 제외할 때는 사유를 입력해 주세요.");
            customerRepository.recordCommonChange(companyId, current.getCustomerId(), before.getId(), authorId,
                    form.getCommonReason(), after == null || after.getContent() == null ? null : after);
        }
        if (!submitted.isEmpty()) throw new IllegalArgumentException("이 고객의 상담 항목을 다시 확인해 주세요.");
        int order = -1;
        for (var item : form.getConsultationItems()) {
            if (item.getId() != 0 || item.getContent() == null || item.getContent().isBlank()) continue;
            if (order < 0) order = customerRepository.nextCommonOrder(companyId, current.getCustomerId());
            customerRepository.insertConsultation(companyId, current.getCustomerId(), authorId, order++, item);
        }
    }

    public WorkDirectory.ArchiveImpact archiveImpact(long companyId, long customerId) {
        return directory.archiveImpact(companyId, customerId);
    }

    @Transactional
    public void archiveCustomer(long companyId, long projectId, CustomerItem form, long taskRevision, long siteRevision) {
        var current = requireProject(companyId, projectId);
        if (!java.util.Objects.equals(current.getProjectVersion(), form.getProjectVersion()))
            throw new org.springframework.dao.OptimisticLockingFailureException("현장 정보가 변경되었습니다.");
        current.setCustomerVersion(form.getCustomerVersion());
        if (customerRepository.updateCustomer(companyId, current, current, true) != 1)
            throw new org.springframework.dao.OptimisticLockingFailureException("고객 정보가 변경되었습니다.");
        // 업무를 수정하는 경로도 같은 고객을 먼저 잠근다. 확인 후 바뀐 업무가 있으면 보관을 롤백한다.
        var impact = archiveImpact(companyId, current.getCustomerId());
        if (impact.taskRevision() != taskRevision || impact.siteRevision() != siteRevision)
            throw new org.springframework.dao.OptimisticLockingFailureException("후속 업무나 현장 자료가 변경되었습니다.");
    }
}
