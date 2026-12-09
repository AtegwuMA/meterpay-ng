package com.theodomart.energy.audit.api;

import com.theodomart.energy.audit.service.AuditService;
import com.theodomart.energy.audit.service.AuditVerificationView;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/audit")
@PreAuthorize("hasRole('ADMIN')")
@Validated
public class AdminAuditController {

	private final AuditService audit;

	public AdminAuditController(AuditService audit) {
		this.audit = audit;
	}

	/** Always 200: a broken chain is a finding to report, not a failed request. */
	@GetMapping("/verify")
	public AuditVerificationView verify() {
		return audit.verify();
	}

}
