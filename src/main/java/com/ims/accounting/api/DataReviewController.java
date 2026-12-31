package com.ims.accounting.api;

import com.ims.accounting.application.DataReviewService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/data-review")
public class DataReviewController {

    private final DataReviewService dataReviewService;

    public DataReviewController(DataReviewService dataReviewService) {
        this.dataReviewService = dataReviewService;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('FINANCE:VIEW')")
    public List<DataReviewService.DataReviewItemView> listOpen() {
        return dataReviewService.listOpen();
    }

    /** The service also checks the permission of the module that owns the entry. */
    @PostMapping("/resolve")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('FINANCE:VIEW')")
    public void resolve(@Valid @RequestBody DataReviewService.ResolveDataReviewCommand command) {
        dataReviewService.resolve(command);
    }
}
