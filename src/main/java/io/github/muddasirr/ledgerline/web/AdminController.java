package io.github.muddasirr.ledgerline.web;

import java.util.List;

import io.github.muddasirr.ledgerline.partition.PartitionManager;
import io.github.muddasirr.ledgerline.reconciliation.ReconciliationService;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin")
public class AdminController {

    private final ReconciliationService reconciliation;
    private final PartitionManager partitions;

    public AdminController(ReconciliationService reconciliation, PartitionManager partitions) {
        this.reconciliation = reconciliation;
        this.partitions = partitions;
    }

    @PostMapping("/reconciliation")
    ReconciliationService.Report reconcile() {
        return reconciliation.run();
    }

    @GetMapping("/partitions")
    List<String> partitions() {
        return partitions.partitions();
    }
}
