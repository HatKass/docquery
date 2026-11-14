package dev.docquery.api.usage;

import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import dev.docquery.api.usage.UsageDtos.MyQuotasResponse;
import dev.docquery.api.usage.UsageDtos.UsageReport;
import dev.docquery.api.user.CurrentUser;

@RestController
class UsageController {

	private final QuotaService quotas;

	private final UsageReportService reports;

	private final SpendingCap spendingCap;

	UsageController(QuotaService quotas, UsageReportService reports, SpendingCap spendingCap) {
		this.quotas = quotas;
		this.reports = reports;
		this.spendingCap = spendingCap;
	}

	/** The caller's quotas, how much of them is left today, and whether questions are paused platform-wide. */
	@GetMapping("/api/me/quotas")
	MyQuotasResponse myQuotas(CurrentUser user) {
		return MyQuotasResponse.of(this.quotas.status(user.id()), this.spendingCap.status().reached());
	}

	/** Tokens and estimated cost of one workspace over the last {@code days} days (owners only). */
	@GetMapping("/api/workspaces/{workspaceId}/usage")
	UsageReport workspaceUsage(@PathVariable UUID workspaceId, @RequestParam(defaultValue = "30") int days,
			CurrentUser user) {
		return this.reports.workspaceReport(workspaceId, days, user);
	}

}
