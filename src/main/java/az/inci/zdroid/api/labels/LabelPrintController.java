package az.inci.zdroid.api.labels;

import az.inci.zdroid.api.auth.CurrentUser;
import az.inci.zdroid.api.common.ApiException;
import az.inci.zdroid.api.common.ErpCalls;
import az.inci.zdroid.api.common.UserStagingLock;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Labels")
@RestController
@RequestMapping("/api/v1/label-print-list")
public class LabelPrintController {

    private final LabelPrintService service;

    public LabelPrintController(LabelPrintService service) {
        this.service = service;
    }

    /**
     * Replaces the caller's list of shelf labels to print (sendBarcodePrintInfo), so repeating it is
     * harmless. Unknown barcodes are left out and listed, as legacy did; the rest are kept.
     */
    @Operation(summary = "Replace my label print list")
    @PutMapping
    public LabelPrintResult replace(@AuthenticationPrincipal Jwt jwt,
                                    @RequestBody @NotNull @Size(max = LabelPrintService.MAX_LABELS) List<@Valid Label> labels) {
        return service.replace(CurrentUser.from(jwt), labels);
    }

    public record Label(@NotBlank @Size(max = 30) String barcode, @Min(1) @Max(1000) int quantity) {
    }

    /** @param unknownBarcodes barcodes the ERP does not know; not added */
    public record LabelPrintResult(int added, List<String> unknownBarcodes) {
    }

    @Service
    public static class LabelPrintService {

        static final int MAX_LABELS = 2000;
        private static final Logger log = LoggerFactory.getLogger(LabelPrintService.class);

        private final LabelPrintRepository repo;
        private final UserStagingLock userLock;

        public LabelPrintService(LabelPrintRepository repo, UserStagingLock userLock) {
            this.repo = repo;
            this.userLock = userLock;
        }

        @Transactional
        public LabelPrintResult replace(CurrentUser user, List<Label> labels) {
            if (labels == null) {
                throw ApiException.badRequest("invalid_body", "A list of labels is required.");
            }
            // The app sends one entry per barcode; add up any repeats rather than fail.
            Map<String, Integer> byBarcode = new LinkedHashMap<>();
            for (Label l : labels) {
                byBarcode.merge(l.barcode().trim(), l.quantity(), Integer::sum);
            }
            userLock.lockResource("zdroid:labels:" + user.userId());
            List<String> unknown = new ArrayList<>();
            ErpCalls.run(() -> {
                repo.clear(user.userId());
                byBarcode.forEach((barcode, qty) -> {
                    if (!repo.add(user.userId(), barcode, qty)) {
                        unknown.add(barcode);
                    }
                });
            });
            log.info("User {} replaced their label list: {} added, {} unknown", user.userId(),
                    byBarcode.size() - unknown.size(), unknown.size());
            return new LabelPrintResult(byBarcode.size() - unknown.size(), List.copyOf(unknown));
        }
    }
}
