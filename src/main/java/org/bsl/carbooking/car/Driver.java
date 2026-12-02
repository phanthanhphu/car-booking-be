package org.bsl.carbooking.car;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
@Document("car_drivers")
public class Driver {
    @Id public String id;
    @Indexed(unique=true, sparse=true) public String employeeCode;
    public String fullName;
    public String phone;
    public String email;
    public String licenseNumber;
    public boolean active=true;
    // Photo is returned only by the authorized driver photo endpoint.
    @com.fasterxml.jackson.annotation.JsonIgnore public String photoBase64;
    @Version public Long version;
}
