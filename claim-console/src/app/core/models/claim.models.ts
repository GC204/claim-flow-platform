export interface ClaimRequest {
  policyNumber: string;
  claimantName: string;
  incidentDate: string;
  claimedAmountCents: number;
  description: string;
}

export interface ClaimResponse {
  id: string;
}

export interface ClaimListItem {
  claimId: string;
  policyNumber: string;
  claimantName: string;
  incidentDate: string;
  claimedAmountCents: number;
  description: string;
  receivedAt: string;
  decisionOutcome: string | null;
  reasonCode: string | null;
  ruleTrace: string[];
  payableAmountCents: number | null;
  decidedAt: string | null;
  paymentId: string | null;
  paymentStatus: string | null;
  ledgerRef: string | null;
  paidAt: string | null;
}

export interface ClaimTimelineResponse {
  claim: ClaimListItem;
  receivedAt: string;
  decision: {
    outcome: string;
    reasonCode: string | null;
    ruleTrace: string[];
    payableAmountCents: number | null;
    decidedAt: string;
  } | null;
  payment: {
    paymentId: string;
    status: string;
    ledgerRef: string;
    amountCents: number;
    paidAt: string;
  } | null;
}

export interface ClaimDraft {
  policyNumber: string;
  claimantName: string;
  incidentDate: string;
  claimedAmountCents: number;
  description: string;
}

export interface ClaimsStats {
  claimsReceived: number;
  approvedCount: number;
  paidCount: number;
  totalDeadLetters: number;
}
