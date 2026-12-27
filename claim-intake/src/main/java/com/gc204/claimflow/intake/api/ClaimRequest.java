package com.gc204.claimflow.intake.api;

import java.time.LocalDate;

public class ClaimRequest {
    private String policyNumber;

    private String claimantName;

    private LocalDate incidentDate;

    private long claimedAmountCents;

    private String description;

    public String getPolicyNumber() {
        return policyNumber;
    }

    public void setPolicyNumber(String policyNumber) {
        this.policyNumber = policyNumber;
    }

    public String getClaimantName() {
        return claimantName;
    }

    public void setClaimantName(String claimantName) {
        this.claimantName = claimantName;
    }

    public LocalDate getIncidentDate() {
        return incidentDate;
    }

    public void setIncidentDate(LocalDate incidentDate) {
        this.incidentDate = incidentDate;
    }

    public long getClaimedAmountCents() {
        return claimedAmountCents;
    }

    public void setClaimedAmountCents(long claimedAmountCents) {
        this.claimedAmountCents = claimedAmountCents;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }
}
