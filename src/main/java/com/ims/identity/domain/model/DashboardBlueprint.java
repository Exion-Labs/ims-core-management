package com.ims.identity.domain.model;

import com.ims.common.VersionedTenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "dashboard_blueprints")
public class DashboardBlueprint extends VersionedTenantEntity {

    @Column(name = "user_id")
    private UUID userId;

    @Column(name = "preset_code", nullable = false, length = 32)
    private String presetCode = BusinessVertical.TRADE_SPAREPARTS.name();

    @Column(name = "title", nullable = false, length = 150)
    private String title;

    @Column(name = "schema_version", nullable = false)
    private int schemaVersion = 1;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "widgets", nullable = false, columnDefinition = "jsonb")
    private List<Map<String, Object>> widgets = new ArrayList<>();

    public UUID getUserId() {
        return userId;
    }

    public void setUserId(UUID userId) {
        this.userId = userId;
    }

    public String getPresetCode() {
        return presetCode;
    }

    public void setPresetCode(String presetCode) {
        this.presetCode = presetCode;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public int getSchemaVersion() {
        return schemaVersion;
    }

    public void setSchemaVersion(int schemaVersion) {
        this.schemaVersion = schemaVersion;
    }

    public List<Map<String, Object>> getWidgets() {
        return widgets;
    }

    public void setWidgets(List<Map<String, Object>> widgets) {
        this.widgets = widgets != null ? new ArrayList<>(widgets) : new ArrayList<>();
    }

    public static Map<String, Object> widgetMap(
            String id,
            String type,
            int x,
            int y,
            int w,
            int h,
            Map<String, Object> props
    ) {
        Map<String, Object> layout = new LinkedHashMap<>();
        layout.put("x", x);
        layout.put("y", y);
        layout.put("w", w);
        layout.put("h", h);

        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("id", id);
        entry.put("type", type);
        entry.put("layout", layout);
        entry.put("props", props != null ? new LinkedHashMap<>(props) : new LinkedHashMap<>());
        return entry;
    }
}
