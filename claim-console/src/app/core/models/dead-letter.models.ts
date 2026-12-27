export interface DeadLetter {
  id: string;
  originalTopic: string;
  eventId: string;
  failureType: string;
  attempts: number;
  createdAt: string;
}

export interface DeadLetterSummary {
  unreplayedCount: number;
  deadLetters: DeadLetter[];
}

export interface DemoFaultStatus {
  enabled: boolean;
  armed: boolean;
  failuresTriggered: number;
}
