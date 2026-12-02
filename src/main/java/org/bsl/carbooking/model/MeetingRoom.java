package org.bsl.carbooking.model;

import org.springframework.data.annotation.*;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Document(collection="meeting_rooms")
public class MeetingRoom {
    @Id private String id;
    @Indexed(unique=true) private String code;
    @Indexed(unique=true, sparse=true) private String color;
    private String name;
    private String location;
    private int capacity;
    private String description;
    private String amenities;
    private List<String> equipmentIds=new ArrayList<>();
    // Email configuration is independent of room create/edit payloads.
    private String mailSenderId;
    private List<String> assignedMailManagerIds = new ArrayList<>();
    private RoomStatus status=RoomStatus.AVAILABLE;
    @CreatedDate private LocalDateTime createdAt;
    @LastModifiedDate private LocalDateTime updatedAt;
    @Version private Long version;

    public String getId(){return id;} public void setId(String id){this.id=id;}
    public String getCode(){return code;} public void setCode(String v){code=v;}
    public String getColor(){return color;} public void setColor(String v){color=v;}
    public String getName(){return name;} public void setName(String v){name=v;}
    public String getLocation(){return location;} public void setLocation(String v){location=v;}
    public int getCapacity(){return capacity;} public void setCapacity(int v){capacity=v;}
    public String getDescription(){return description;} public void setDescription(String v){description=v;}
    public String getAmenities(){return amenities;} public void setAmenities(String v){amenities=v;}
    public List<String> getEquipmentIds(){return equipmentIds==null?List.of():equipmentIds;} public void setEquipmentIds(List<String> v){equipmentIds=v==null?new ArrayList<>():new ArrayList<>(v);}
    public String getMailSenderId(){return mailSenderId;} public void setMailSenderId(String id){mailSenderId=id;}
    public List<String> getAssignedMailManagerIds(){return assignedMailManagerIds==null?List.of():assignedMailManagerIds;}
    public void setAssignedMailManagerIds(List<String> ids){assignedMailManagerIds=ids==null?new ArrayList<>():new ArrayList<>(ids);}
    public RoomStatus getStatus(){return status;} public void setStatus(RoomStatus v){status=v;}
    public LocalDateTime getCreatedAt(){return createdAt;} public LocalDateTime getUpdatedAt(){return updatedAt;}
    public Long getVersion(){return version;}
}
