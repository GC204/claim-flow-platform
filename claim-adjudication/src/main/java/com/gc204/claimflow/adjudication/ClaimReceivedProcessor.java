package com.gc204.claimflow.adjudication;

public interface ClaimReceivedProcessor {
    void process(String message);
}
