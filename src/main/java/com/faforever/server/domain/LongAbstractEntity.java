package com.faforever.server.domain;

import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.MappedSuperclass;
import lombok.Getter;
import org.jspecify.annotations.Nullable;

@Getter
@MappedSuperclass
abstract class LongAbstractEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private @Nullable Long id;

    protected void setId(long id) {
        if (this.id == null) {
            throw new IllegalStateException("Id already set");
        }
        this.id = id;
    }
}
