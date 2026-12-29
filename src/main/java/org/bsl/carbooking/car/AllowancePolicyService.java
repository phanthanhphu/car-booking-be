package org.bsl.carbooking.car;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.*;
import org.bsl.carbooking.exception.AppException;
import org.bsl.carbooking.model.User;
import org.springframework.stereotype.Service;

@Service
public class AllowancePolicyService {
  public record PolicyRequest(
      @NotBlank @Size(max = 120) String name,
      @NotNull LocalDate effectiveFrom,
      LocalDate effectiveTo,
      @Min(1) @Max(24) int blockHours,
      @Min(0) long zone1Rate,
      @Min(0) long zone2Rate,
      @Min(0) long zone3Rate,
      List<AllowancePolicy.ZoneRate> zoneRates,
      List<AllowancePolicy.ProvinceZone> provinces,
      Boolean autoClosePrevious) {}

  private final AllowancePolicyRepository policies;
  private final CarBookingWriteGate gate;

  public AllowancePolicyService(AllowancePolicyRepository policies, CarBookingWriteGate gate) {
    this.policies = policies;
    this.gate = gate;
  }

  private void requireManager(User u) {
    if (u == null || !u.isEnabled() || u.getRole() == null || !u.getRole().canManageCars()) {
      throw AppException.forbidden("Car Booking Manager or Admin permission required.");
    }
  }

  private static List<AllowancePolicy.ProvinceZone> defaultProvinces() {
    return List.of(
        new AllowancePolicy.ProvinceZone("Sóc Trăng", 0),
        new AllowancePolicy.ProvinceZone("Bạc Liêu", 0),
        new AllowancePolicy.ProvinceZone("Hậu Giang", 0),
        new AllowancePolicy.ProvinceZone("Cần Thơ", 1),
        new AllowancePolicy.ProvinceZone("Vĩnh Long", 1),
        new AllowancePolicy.ProvinceZone("Trà Vinh", 1),
        new AllowancePolicy.ProvinceZone("Cà Mau", 1),
        new AllowancePolicy.ProvinceZone("Long An", 2),
        new AllowancePolicy.ProvinceZone("Tiền Giang", 2),
        new AllowancePolicy.ProvinceZone("Bến Tre", 2),
        new AllowancePolicy.ProvinceZone("An Giang", 2),
        new AllowancePolicy.ProvinceZone("Đồng Tháp", 2),
        new AllowancePolicy.ProvinceZone("Kiên Giang", 2),
        new AllowancePolicy.ProvinceZone("HCM", 3),
        new AllowancePolicy.ProvinceZone("Bình Dương", 3),
        new AllowancePolicy.ProvinceZone("Đồng Nai", 3),
        new AllowancePolicy.ProvinceZone("Bà Rịa Vũng Tàu", 3),
        new AllowancePolicy.ProvinceZone("Tây Ninh", 3),
        new AllowancePolicy.ProvinceZone("Bình Phước", 3));
  }

  private List<AllowancePolicy> ensureSeeded() {
    List<AllowancePolicy> all = policies.findAll();
    if (!all.isEmpty()) return all;
    AllowancePolicy seed = new AllowancePolicy();
    seed.name = "Quy chế công tác phí 2026";
    seed.effectiveFrom = LocalDate.of(2026, 1, 1);
    seed.effectiveTo = null;
    seed.blockHours = 6;
    seed.zone1Rate = 60000L;
    seed.zone2Rate = 65000L;
    seed.zone3Rate = 80000L;
    seed.zoneRates = List.of(
        new AllowancePolicy.ZoneRate(1, 60000L),
        new AllowancePolicy.ZoneRate(2, 65000L),
        new AllowancePolicy.ZoneRate(3, 80000L));
    seed.provinces = defaultProvinces();
    return List.of(policies.save(seed));
  }

  private static AllowancePolicy withNormalizedZoneRates(AllowancePolicy p) {
    if (p.zoneRates == null || p.zoneRates.isEmpty()) {
      p.zoneRates = List.of(
          new AllowancePolicy.ZoneRate(1, p.zone1Rate),
          new AllowancePolicy.ZoneRate(2, p.zone2Rate),
          new AllowancePolicy.ZoneRate(3, p.zone3Rate));
    }
    return p;
  }

  public List<AllowancePolicy> list(User actor) {
    requireManager(actor);
    return ensureSeeded().stream()
        .map(AllowancePolicyService::withNormalizedZoneRates)
        .sorted(Comparator.comparing((AllowancePolicy p) -> p.effectiveFrom, Comparator.nullsLast(Comparator.reverseOrder())))
        .toList();
  }

  private static boolean overlaps(LocalDate fromA, LocalDate toA, LocalDate fromB, LocalDate toB) {
    LocalDate endA = toA == null ? LocalDate.of(9999, 12, 31) : toA;
    LocalDate endB = toB == null ? LocalDate.of(9999, 12, 31) : toB;
    return !fromA.isAfter(endB) && !fromB.isAfter(endA);
  }

  private static List<AllowancePolicy.ZoneRate> normalizeZoneRates(PolicyRequest req) {
    List<AllowancePolicy.ZoneRate> raw = req.zoneRates();
    if (raw == null || raw.isEmpty()) {
      if (req.zone1Rate() < 0 || req.zone2Rate() < 0 || req.zone3Rate() < 0) {
        throw AppException.badRequest("INVALID_RATE", "Zone rates cannot be negative.");
      }
      return List.of(
          new AllowancePolicy.ZoneRate(1, req.zone1Rate()),
          new AllowancePolicy.ZoneRate(2, req.zone2Rate()),
          new AllowancePolicy.ZoneRate(3, req.zone3Rate()));
    }
    List<AllowancePolicy.ZoneRate> out = new ArrayList<>();
    Set<Integer> seen = new HashSet<>();
    for (AllowancePolicy.ZoneRate row : raw) {
      if (row == null) continue;
      if (row.zone() < 1 || row.zone() > 20) {
        throw AppException.badRequest("INVALID_ZONE", "Zone number must be between 1 and 20.");
      }
      if (row.rate() < 0) {
        throw AppException.badRequest("INVALID_RATE", "Zone rates cannot be negative.");
      }
      if (!seen.add(row.zone())) {
        throw AppException.badRequest("DUPLICATE_ZONE", "Duplicate zone: Zone " + row.zone());
      }
      out.add(new AllowancePolicy.ZoneRate(row.zone(), row.rate()));
    }
    if (out.isEmpty()) {
      throw AppException.badRequest("INVALID_ZONE", "At least one zone rate is required.");
    }
    out.sort(Comparator.comparingInt(AllowancePolicy.ZoneRate::zone));
    return out;
  }

  private static List<AllowancePolicy.ProvinceZone> normalizeProvinces(
      List<AllowancePolicy.ProvinceZone> input, Set<Integer> allowedZones) {
    if (input == null || input.isEmpty()) {
      throw AppException.badRequest("INVALID_PROVINCES", "At least one province mapping is required.");
    }
    List<AllowancePolicy.ProvinceZone> out = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (AllowancePolicy.ProvinceZone row : input) {
      if (row == null || row.province() == null) continue;
      String prov = row.province().trim().replaceAll("\\s+", " ");
      if (prov.isEmpty() || prov.length() > 80) {
        throw AppException.badRequest("INVALID_PROVINCE", "Province name must be 1 to 80 characters.");
      }
      if (row.zone() != 0 && !allowedZones.contains(row.zone())) {
        throw AppException.badRequest("INVALID_ZONE", "Zone " + row.zone() + " is not configured in this policy.");
      }
      String key = prov.toLowerCase(Locale.ROOT);
      if (!seen.add(key)) {
        throw AppException.badRequest("DUPLICATE_PROVINCE", "Duplicate province: " + prov);
      }
      out.add(new AllowancePolicy.ProvinceZone(prov, row.zone()));
    }
    if (out.isEmpty()) {
      throw AppException.badRequest("INVALID_PROVINCES", "At least one province mapping is required.");
    }
    return out;
  }

  public AllowancePolicy save(String id, PolicyRequest req, User actor) {
    requireManager(actor);
    return gate.execute(() -> {
      synchronized (this) {
        String name = req.name() == null ? "" : req.name().trim().replaceAll("\\s+", " ");
        if (name.isEmpty() || name.length() > 120) {
          throw AppException.badRequest("INVALID_POLICY_NAME", "Policy name is required (max 120 characters).");
        }
        if (req.effectiveFrom() == null) {
          throw AppException.badRequest("INVALID_PERIOD", "Effective start date is required.");
        }
        if (req.effectiveTo() != null && req.effectiveTo().isBefore(req.effectiveFrom())) {
          throw AppException.badRequest("INVALID_PERIOD", "Effective end date cannot be before start date.");
        }
        if (req.blockHours() < 1 || req.blockHours() > 24) {
          throw AppException.badRequest("INVALID_BLOCK_HOURS", "Block hours must be between 1 and 24.");
        }
        List<AllowancePolicy.ZoneRate> zoneRates = normalizeZoneRates(req);
        Set<Integer> allowedZones = new HashSet<>();
        Map<Integer, Long> rateByZone = new HashMap<>();
        for (AllowancePolicy.ZoneRate zr : zoneRates) {
          allowedZones.add(zr.zone());
          rateByZone.put(zr.zone(), zr.rate());
        }
        List<AllowancePolicy.ProvinceZone> provs = normalizeProvinces(req.provinces(), allowedZones);
        List<AllowancePolicy> existing = ensureSeeded();
        AllowancePolicy target = id == null
            ? new AllowancePolicy()
            : existing.stream().filter(p -> Objects.equals(p.id, id)).findFirst()
                .orElseThrow(() -> AppException.notFound("Allowance policy not found."));

        List<AllowancePolicy> toAutoClose = new ArrayList<>();
        for (AllowancePolicy other : existing) {
          if (Objects.equals(other.id, id)) continue;
          if (!overlaps(req.effectiveFrom(), req.effectiveTo(), other.effectiveFrom, other.effectiveTo)) continue;
          boolean canAutoClose = id == null
              && !Boolean.FALSE.equals(req.autoClosePrevious())
              && other.effectiveTo == null
              && req.effectiveFrom().isAfter(other.effectiveFrom);
          if (canAutoClose) {
            toAutoClose.add(other);
          } else {
            throw AppException.conflict(
                "OVERLAPPING_POLICY",
                "Effective period overlaps with existing policy: " + other.name);
          }
        }
        for (AllowancePolicy prev : toAutoClose) {
          prev.effectiveTo = req.effectiveFrom().minusDays(1);
          prev.updatedBy = actor.getFullName();
          policies.save(prev);
        }
        target.name = name;
        target.effectiveFrom = req.effectiveFrom();
        target.effectiveTo = req.effectiveTo();
        target.blockHours = req.blockHours();
        target.zone1Rate = rateByZone.getOrDefault(1, 0L);
        target.zone2Rate = rateByZone.getOrDefault(2, 0L);
        target.zone3Rate = rateByZone.getOrDefault(3, 0L);
        target.zoneRates = zoneRates;
        target.provinces = provs;
        target.updatedBy = actor.getFullName();
        return policies.save(target);
      }
    });
  }

  public void delete(String id, User actor) {
    requireManager(actor);
    gate.execute(() -> {
      synchronized (this) {
        List<AllowancePolicy> all = ensureSeeded();
        if (all.size() <= 1) {
          throw AppException.conflict("LAST_POLICY", "At least one allowance policy must remain.");
        }
        AllowancePolicy target = all.stream().filter(p -> Objects.equals(p.id, id)).findFirst()
            .orElseThrow(() -> AppException.notFound("Allowance policy not found."));
        policies.deleteById(target.id);
        return null;
      }
    });
  }
}
