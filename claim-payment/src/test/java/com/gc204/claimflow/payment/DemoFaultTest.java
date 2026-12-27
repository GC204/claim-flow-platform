package com.gc204.claimflow.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import com.gc204.claimflow.payment.service.DemoFault;

class DemoFaultTest {
    @Test
    void disabledFaultDoesNotFireAndCannotBeArmed() {
        DemoFault fault = new DemoFault(false);

        assertThatCode(fault::afterLedgerCommit).doesNotThrowAnyException();
        assertThatThrownBy(fault::arm).isInstanceOf(IllegalStateException.class);
        assertThat(fault.failuresTriggered()).isZero();
    }
}
