package com.aiworker.cost.api;

import com.aiworker.common.result.R;
import com.aiworker.cost.PriceVersionDraft;
import com.aiworker.cost.PriceVersionService;
import com.aiworker.cost.model.PriceVersionEntity;
import com.aiworker.workspace.core.annotation.RequireWorkspaceRole;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Administrative CRUD for model price versions. Prices are platform-wide
 * reference data, so every mutation requires the workspace admin role.
 */
@Tag(name = "成本价格版本")
@RestController
@RequestMapping("/api/v1/cost/prices")
@RequiredArgsConstructor
public class PriceVersionController {

    private final PriceVersionService prices;

    @Operation(summary = "List model price versions, optionally filtered by provider/model.")
    @GetMapping
    @RequireWorkspaceRole("viewer")
    public R<List<PriceVersionEntity>> list(@RequestParam(required = false) String provider,
                                            @RequestParam(required = false) String model) {
        return R.ok(prices.list(provider, model));
    }

    @Operation(summary = "Create a model price version.")
    @PostMapping
    @RequireWorkspaceRole("admin")
    public R<PriceVersionEntity> create(@RequestBody PriceVersionDraft body) {
        return R.ok(prices.create(body));
    }

    @Operation(summary = "Update a model price version.")
    @PutMapping("/{id}")
    @RequireWorkspaceRole("admin")
    public R<PriceVersionEntity> update(@PathVariable Long id,
                                        @RequestBody PriceVersionDraft body) {
        return R.ok(prices.update(id, body));
    }

    @Operation(summary = "Disable a model price version; the row is kept for history.")
    @DeleteMapping("/{id}")
    @RequireWorkspaceRole("admin")
    public R<Void> delete(@PathVariable Long id) {
        prices.delete(id);
        return R.ok();
    }
}
