package com.ledge.ledger.api;

import com.ledge.ledger.domain.AccountNotFoundException;
import com.ledge.ledger.domain.DuplicateSourceConflictException;
import com.ledge.ledger.domain.InvalidEntryException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Maps ledger errors to RFC 9457 problem+json responses. */
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(InvalidEntryException.class)
    ProblemDetail invalid(InvalidEntryException e) {
        return problem(HttpStatus.UNPROCESSABLE_ENTITY, "invalid_entry", e.getMessage());
    }

    @ExceptionHandler(AccountNotFoundException.class)
    ProblemDetail notFound(AccountNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "account_not_found", e.getMessage());
    }

    @ExceptionHandler(DuplicateSourceConflictException.class)
    ProblemDetail conflict(DuplicateSourceConflictException e) {
        return problem(HttpStatus.CONFLICT, "duplicate_source", e.getMessage());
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
