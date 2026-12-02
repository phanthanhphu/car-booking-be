package org.bsl.carbooking.car;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
@Document("car_locations")
public class CarLocation {
  @Id public String id;
  public String name, address;
  @Indexed(unique=true) public String normalizedKey;
  public boolean pickupAllowed=true, destinationAllowed=true, active=true;
  @Version public Long version;
  public String label(){return address==null || address.isBlank()?name:name+" — "+address;}
}
