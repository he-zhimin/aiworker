package com.aiworker.cost;

import com.aiworker.cost.model.PriceVersionEntity;
import com.aiworker.cost.repository.PriceVersionMapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * CRUD and lookup for versioned model prices. Windows are half-open and
 * non-overlapping per provider/model; lookups at a point in time return at
 * most one enabled version.
 */
@Service
public class PriceVersionService {

    private final PriceVersionMapper prices;

    public PriceVersionService(PriceVersionMapper prices) {
        this.prices = prices;
    }

    public Optional<PriceVersionEntity> resolve(String provider, String model, Instant at) {
        String p = requireText(provider, "provider");
        String m = requireText(model, "model");
        if (at == null) throw new IllegalArgumentException("at is required");
        PriceVersionEntity found = prices.selectOne(new QueryWrapper<PriceVersionEntity>()
                .eq("provider", p)
                .eq("model", m)
                .eq("enabled", Boolean.TRUE)
                .le("effective_from", at)
                .and(w -> w.isNull("effective_to").or().gt("effective_to", at))
                .orderByDesc("effective_from")
                .last("LIMIT 1"));
        return Optional.ofNullable(found);
    }

    public List<PriceVersionEntity> list(String provider, String model) {
        QueryWrapper<PriceVersionEntity> query = new QueryWrapper<>();
        if (provider != null && !provider.isBlank()) query.eq("provider", provider.trim());
        if (model != null && !model.isBlank()) query.eq("model", model.trim());
        query.orderByAsc("provider").orderByAsc("model").orderByDesc("effective_from");
        return prices.selectList(query);
    }

    public PriceVersionEntity create(PriceVersionDraft draft) {
        PriceVersionDraft normalized = validate(draft);
        rejectOverlap(null, normalized);
        Instant now = Instant.now();
        PriceVersionEntity entity = new PriceVersionEntity();
        entity.setId(IdWorker.getId());
        apply(entity, normalized);
        entity.setCreateTime(now);
        entity.setUpdateTime(now);
        entity.setDeleted(0);
        prices.insert(entity);
        return entity;
    }

    public PriceVersionEntity update(long id, PriceVersionDraft draft) {
        requirePositive(id, "id");
        PriceVersionEntity existing = prices.selectById(id);
        if (existing == null) {
            throw new IllegalArgumentException("price version not found: id=" + id);
        }
        PriceVersionDraft normalized = validate(draft);
        rejectOverlap(id, normalized);
        apply(existing, normalized);
        existing.setUpdateTime(Instant.now());
        prices.updateById(existing);
        return existing;
    }

    public void delete(long id) {
        requirePositive(id, "id");
        PriceVersionEntity existing = prices.selectById(id);
        if (existing == null) {
            throw new IllegalArgumentException("price version not found: id=" + id);
        }
        existing.setEnabled(false);
        existing.setUpdateTime(Instant.now());
        prices.updateById(existing);
    }

    private void rejectOverlap(Long selfId, PriceVersionDraft draft) {
        List<PriceVersionEntity> peers = prices.selectList(new QueryWrapper<PriceVersionEntity>()
                .eq("provider", draft.provider())
                .eq("model", draft.model())
                .eq("enabled", Boolean.TRUE)
                .ne(selfId != null, "id", selfId));
        for (PriceVersionEntity peer : peers) {
            if (overlaps(peer.getEffectiveFrom(), peer.getEffectiveTo(),
                    draft.effectiveFrom(), draft.effectiveTo())) {
                throw new IllegalArgumentException("price window overlaps an existing version: provider="
                        + draft.provider() + ", model=" + draft.model()
                        + ", existingId=" + peer.getId()
                        + ", existingFrom=" + peer.getEffectiveFrom()
                        + ", existingTo=" + peer.getEffectiveTo()
                        + ", requestedFrom=" + draft.effectiveFrom()
                        + ", requestedTo=" + draft.effectiveTo());
            }
        }
    }

    private static boolean overlaps(Instant aFrom, Instant aTo, Instant bFrom, Instant bTo) {
        boolean aStartsBeforeBEnds = bTo == null || aFrom.isBefore(bTo);
        boolean bStartsBeforeAEnds = aTo == null || bFrom.isBefore(aTo);
        return aStartsBeforeBEnds && bStartsBeforeAEnds;
    }

    private static PriceVersionDraft validate(PriceVersionDraft in) {
        if (in == null) throw new IllegalArgumentException("price version definition is required");
        String provider = requireText(in.provider(), "provider");
        if (provider.length() > 100) {
            throw new IllegalArgumentException("provider is too long: provider=" + provider);
        }
        String model = requireText(in.model(), "model");
        if (model.length() > 200) {
            throw new IllegalArgumentException("model is too long: model=" + model);
        }
        String currency = in.currency() == null || in.currency().isBlank()
                ? "CNY" : in.currency().trim().toUpperCase();
        if (currency.length() > 16) {
            throw new IllegalArgumentException("currency is too long: currency=" + currency);
        }
        requireNonNegative(in.inputPricePerM(), "inputPricePerM");
        requireNonNegative(in.outputPricePerM(), "outputPricePerM");
        requireNonNegative(in.cacheReadPricePerM(), "cacheReadPricePerM");
        requireNonNegative(in.cacheWritePricePerM(), "cacheWritePricePerM");
        requireNonNegative(in.reasoningPricePerM(), "reasoningPricePerM");
        if (in.effectiveFrom() == null) {
            throw new IllegalArgumentException("effectiveFrom is required: provider=" + provider
                    + ", model=" + model);
        }
        if (in.effectiveTo() != null && !in.effectiveTo().isAfter(in.effectiveFrom())) {
            throw new IllegalArgumentException("effectiveTo must be after effectiveFrom: effectiveTo="
                    + in.effectiveTo() + ", effectiveFrom=" + in.effectiveFrom());
        }
        String note = in.note() == null ? null : in.note().trim();
        if (note != null && note.length() > 500) {
            throw new IllegalArgumentException("note is too long: length=" + note.length());
        }
        return new PriceVersionDraft(provider, model, currency,
                in.inputPricePerM(), in.outputPricePerM(), in.cacheReadPricePerM(),
                in.cacheWritePricePerM(), in.reasoningPricePerM(),
                in.effectiveFrom(), in.effectiveTo(),
                in.enabled() == null || in.enabled(), note);
    }

    private static void apply(PriceVersionEntity entity, PriceVersionDraft in) {
        entity.setProvider(in.provider());
        entity.setModel(in.model());
        entity.setCurrency(in.currency());
        entity.setInputPricePerM(in.inputPricePerM());
        entity.setOutputPricePerM(in.outputPricePerM());
        entity.setCacheReadPricePerM(in.cacheReadPricePerM());
        entity.setCacheWritePricePerM(in.cacheWritePricePerM());
        entity.setReasoningPricePerM(in.reasoningPricePerM());
        entity.setEffectiveFrom(in.effectiveFrom());
        entity.setEffectiveTo(in.effectiveTo());
        entity.setEnabled(in.enabled());
        entity.setNote(in.note());
    }

    private static void requireNonNegative(BigDecimal value, String field) {
        if (value == null) {
            throw new IllegalArgumentException(field + " is required");
        }
        if (value.signum() < 0) {
            throw new IllegalArgumentException(field + " must not be negative: " + field + "="
                    + value.toPlainString());
        }
    }

    private static String requireText(String value, String field) {
        String text = value == null ? "" : value.trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException(field + " is required: " + field + "=" + value);
        }
        return text;
    }

    private static void requirePositive(long value, String field) {
        if (value <= 0) throw new IllegalArgumentException(field + " must be positive: " + field + "=" + value);
    }
}
