package com.theodomart.energy.reporting.service;

import java.time.YearMonth;
import java.util.UUID;

/**
 * A landlord's building over one calendar month in Lagos time (DESIGN 17.19). A null period is the current month.
 * Someone else's building is a 404, and a month that has not begun a 400. Every unit is listed, in label order.
 */
public interface ReportService {

	ConsumptionReportView consumption(UUID landlordId, UUID buildingId, YearMonth period);

	RevenueReportView revenue(UUID landlordId, UUID buildingId, YearMonth period);

}
