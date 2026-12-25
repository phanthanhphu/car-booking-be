package org.bsl.carbooking.model;

public enum Role {
    USER,
    VIEWER,
    ROOM_MANAGER,
    ADMIN,
    CAR_MANAGER,
    CAR_DISPATCHER;

    /** Fleet operations only; does not grant system or legacy room administration. */
    public boolean canManageCars() { return this == ADMIN || this == CAR_MANAGER || this == CAR_DISPATCHER; }
    public boolean canReviewDispatch() { return this == ADMIN || this == CAR_MANAGER; }
    public boolean canReviewCarRequests() { return this == ADMIN || this == CAR_MANAGER || this == ROOM_MANAGER; }

    public boolean canViewAllBookings() {
        return this == VIEWER || this == ROOM_MANAGER || this == ADMIN;
    }

    public boolean canManageBookings() {
        return this == ROOM_MANAGER || this == ADMIN;
    }

    public boolean canManageRooms() {
        return this == ROOM_MANAGER || this == ADMIN;
    }

    public boolean canManageUsers() {
        return this == ADMIN;
    }

    public boolean isReadOnly() {
        return this == VIEWER;
    }
}
