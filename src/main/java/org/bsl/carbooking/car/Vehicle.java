package org.bsl.carbooking.car;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
@Document("car_vehicles")
public class Vehicle {
    @Id public String id;
    @Indexed(unique=true) public String plateNumber;
    public String name;
    public String type;
    public int seats;
    public boolean active=true;
    // Kept out of list and dispatch JSON; fetched through authorized photo endpoints.
    @com.fasterxml.jackson.annotation.JsonIgnore public String photoBase64;
    @Version public Long version;
}
