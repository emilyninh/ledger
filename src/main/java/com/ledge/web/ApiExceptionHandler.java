package com.ledge.web;

import com.ledge.idempotency.IdempotencyKeyInProgressException;
import com.ledge.idempotency.InvalidIdempotencyKeyException;
import com.ledge.ledger.domain.AccountNotFoundException;
import com.ledge.ledger.domain.DuplicateSourceConflictException;
import com.ledge.ledger.domain.InsufficientFundsException;
import com.ledge.ledger.domain.InvalidEntryException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Maps domain errors to RFC 9457 problem+json responses. `title` is a stable machine-readable code. */
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(InvalidEntryException.class)
    ProblemDetail invalid(InvalidEntryException e) {
        return problem(HttpStatus.UNPROCESSABLE_ENTITY, "invalid_entry", e.getMessage());
    }

    @ExceptionHandler(InsufficientFundsException.class)
    ProblemDetail insufficientFunds(InsufficientFundsException e) {
        return problem(HttpStatus.UNPROCESSABLE_ENTITY, "insufficient_funds", e.getMessage());
    }

    @ExceptionHandler(AccountNotFoundException.class)
    ProblemDetail notFound(AccountNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "account_not_found", e.getMessage());
    }

    @ExceptionHandler(DuplicateSourceConflictException.class)
    ProblemDetail conflict(DuplicateSourceConflictException e) {
        return problem(HttpStatus.CONFLICT, "duplicate_source", e.getMessage());
    }

    @ExceptionHandler(InvalidIdempotencyKeyException.class)
    ProblemDetail badKey(InvalidIdempotencyKeyException e) {
        return problem(HttpStatus.UNPROCESSABLE_ENTITY, "idempotency_key_invalid", e.getMessage());
    }

    @ExceptionHandler(IdempotencyKeyInProgressException.class)
    ProblemDetail inProgress(IdempotencyKeyInProgressException e) {
        return problem(HttpStatus.CONFLICT, "idempotency_key_in_progress", e.getMessage());
    }

    @ExceptionHandler(DuplicateKeyException.class)
    ProblemDetail duplicateAccount(DuplicateKeyException e) {
        return problem(HttpStatus.CONFLICT, "already_exists",
                "an account with this owner, name and currency already exists");
    }

    private static ProblemDetail problem(HttpStatus status, String code, String detail) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(status, detail);
        pd.setTitle(code);
        return pd;
    }
}
