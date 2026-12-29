package org.bsl.carbooking.car;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.mapping.Document;

@Document("car_allowance_policies")
public class AllowancePolicy {
  public record ProvinceZone(String province, int zone) {}
  public record ZoneRate(int zone, long rate) {}

  @Id public String id;
  public String name;
  public LocalDate effectiveFrom;
  /** Null means open-ended (effective until superseded). */
  public LocalDate effectiveTo;
  public int blockHours = 6;
  public long zone1Rate = 60000L;
  public long zone2Rate = 65000L;
  public long zone3Rate = 80000L;
  public List<ZoneRate> zoneRates;
  public List<ProvinceZone> provinces;
  @CreatedDate public LocalDateTime createdAt;
  @LastModifiedDate public LocalDateTime updatedAt;
  public String updatedBy;
  @Version public Long version;
}
