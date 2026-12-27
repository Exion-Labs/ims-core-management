package com.ims.identity.domain.service;

import com.ims.entitlement.spi.Feature;
import com.ims.identity.domain.model.BusinessVertical;
import com.ims.identity.domain.model.DashboardBlueprint;
import com.ims.identity.domain.model.Permission;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Canonical catalog of allowed dashboard widgets, their RBAC/feature requirements,
 * and default vertical presets.
 */
public final class DashboardWidgetCatalog {

    public record WidgetMeta(
            String type,
            String category,
            String defaultTitle,
            String description,
            int defaultW,
            int defaultH,
            Feature requiredFeature,
            String requiredPermission
    ) {}

    public record WidgetPlacement(
            String id,
            String type,
            int x,
            int y,
            int w,
            int h,
            Map<String, Object> props
    ) {
        public Map<String, Object> toMap() {
            return DashboardBlueprint.widgetMap(id, type, x, y, w, h, props);
        }
    }

    public static final List<WidgetMeta> ALL_WIDGETS = List.of(
            new WidgetMeta(
                    "kpi.inventory_valuation",
                    "Financial KPI",
                    "Total Inventory Value",
                    "Cost valuation of current stock across warehouses",
                    3, 1,
                    Feature.STOCK,
                    Permission.FINANCE_VIEW.getCode()
            ),
            new WidgetMeta(
                    "kpi.open_sales_orders",
                    "Operations KPI",
                    "Open Sales Orders",
                    "Active customer orders pending shipment or completion",
                    3, 1,
                    Feature.SALES,
                    Permission.ORDER_VIEW.getCode()
            ),
            new WidgetMeta(
                    "kpi.open_purchase_orders",
                    "Operations KPI",
                    "Open Purchase Orders",
                    "Inbound supplier orders in transit or awaiting receipt",
                    3, 1,
                    Feature.PURCHASING,
                    Permission.ORDER_VIEW.getCode()
            ),
            new WidgetMeta(
                    "kpi.low_stock_alerts",
                    "Inventory KPI",
                    "Low Stock Alerts",
                    "Items below minimum stock threshold with health percentage",
                    3, 1,
                    Feature.STOCK,
                    Permission.STOCK_VIEW.getCode()
            ),
            new WidgetMeta(
                    "kpi.todays_appointments",
                    "Appointments KPI",
                    "Today's Appointments",
                    "Scheduled, arrived, and completed bookings for today",
                    3, 1,
                    Feature.APPOINTMENTS,
                    Permission.ORDER_VIEW.getCode()
            ),
            new WidgetMeta(
                    "chart.order_volume_30d",
                    "Analytics Chart",
                    "30-Day Order Volume",
                    "Daily Sales and Purchase Order activity over the last 30 days",
                    12, 2,
                    Feature.SALES,
                    Permission.ORDER_VIEW.getCode()
            ),
            new WidgetMeta(
                    "panel.appointments_board",
                    "Appointments Board",
                    "Upcoming Appointments",
                    "Interactive appointment queue with check-in, completion, and walk-in booking",
                    12, 3,
                    Feature.APPOINTMENTS,
                    Permission.ORDER_VIEW.getCode()
            ),
            new WidgetMeta(
                    "panel.recent_orders",
                    "Operations Table",
                    "Recent Orders",
                    "Latest Sales and Purchase Orders with statuses and amounts",
                    6, 3,
                    Feature.SALES,
                    Permission.ORDER_VIEW.getCode()
            ),
            new WidgetMeta(
                    "panel.low_stock_list",
                    "Inventory Table",
                    "Low Stock Reorder List",
                    "Critical and below-minimum items needing replenishment",
                    6, 3,
                    Feature.STOCK,
                    Permission.STOCK_VIEW.getCode()
            )
    );

    private static final Map<String, WidgetMeta> BY_TYPE;

    static {
        Map<String, WidgetMeta> map = new LinkedHashMap<>();
        for (WidgetMeta meta : ALL_WIDGETS) {
            map.put(meta.type(), meta);
        }
        BY_TYPE = Map.copyOf(map);
    }

    private DashboardWidgetCatalog() {
    }

    public static Optional<WidgetMeta> find(String type) {
        if (type == null || type.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(BY_TYPE.get(type.trim()));
    }

    public static String defaultTitleFor(BusinessVertical vertical) {
        return switch (vertical) {
            case SALON -> "Salon Operations Dashboard";
            case FLOWER_DECOR -> "Events & Floral Dashboard";
            case TRADE_SPAREPARTS -> "Spare Parts Operations Dashboard";
        };
    }

    public static List<Map<String, Object>> defaultWidgetsFor(BusinessVertical vertical) {
        List<WidgetPlacement> placements = switch (vertical) {
            case SALON -> List.of(
                    new WidgetPlacement("w-apt-today", "kpi.todays_appointments", 0, 0, 4, 1, Map.of("title", "Today's Appointments")),
                    new WidgetPlacement("w-so-open", "kpi.open_sales_orders", 4, 0, 4, 1, Map.of("title", "Open Bills / Orders")),
                    new WidgetPlacement("w-low-stock", "kpi.low_stock_alerts", 8, 0, 4, 1, Map.of("title", "Low Retail & Backbar")),
                    new WidgetPlacement("w-apt-board", "panel.appointments_board", 0, 1, 12, 3, Map.of("title", "Upcoming Appointments")),
                    new WidgetPlacement("w-chart-vol", "chart.order_volume_30d", 0, 4, 12, 2, Map.of("title", "30-Day Order Volume")),
                    new WidgetPlacement("w-recent", "panel.recent_orders", 0, 6, 6, 3, Map.of("title", "Recent Bills & Orders")),
                    new WidgetPlacement("w-low-list", "panel.low_stock_list", 6, 6, 6, 3, Map.of("title", "Low Stock Reorder List"))
            );
            case FLOWER_DECOR, TRADE_SPAREPARTS -> List.of(
                    new WidgetPlacement("w-inv-val", "kpi.inventory_valuation", 0, 0, 3, 1, Map.of("title", "Total Inventory Value")),
                    new WidgetPlacement("w-so-open", "kpi.open_sales_orders", 3, 0, 3, 1, Map.of("title", "Open Sales Orders")),
                    new WidgetPlacement("w-po-open", "kpi.open_purchase_orders", 6, 0, 3, 1, Map.of("title", "Open Purchase Orders")),
                    new WidgetPlacement("w-low-stock", "kpi.low_stock_alerts", 9, 0, 3, 1, Map.of("title", "Low Stock Alerts")),
                    new WidgetPlacement("w-chart-vol", "chart.order_volume_30d", 0, 1, 12, 2, Map.of("title", "30-Day Order Volume")),
                    new WidgetPlacement("w-recent", "panel.recent_orders", 0, 3, 6, 3, Map.of("title", "Recent Orders")),
                    new WidgetPlacement("w-low-list", "panel.low_stock_list", 6, 3, 6, 3, Map.of("title", "Low Stock Alerts"))
            );
        };
        List<Map<String, Object>> out = new ArrayList<>(placements.size());
        for (WidgetPlacement p : placements) {
            out.add(p.toMap());
        }
        return out;
    }

    /**
     * Initial per-tenant feature overrides applied when provisioning a new tenant
     * for the given vertical. Existing tenants can always be individually customized
     * later via Platform Console -> Feature Overrides.
     */
    public static Map<Feature, Boolean> defaultFeatureOverridesFor(BusinessVertical vertical) {
        Map<Feature, Boolean> map = new LinkedHashMap<>();
        switch (vertical) {
            case SALON -> {
                map.put(Feature.SALES, true);
                map.put(Feature.PURCHASING, true);
                map.put(Feature.IMPORT_EXPORT, true);
                map.put(Feature.APPOINTMENTS, true);
                map.put(Feature.WALK_IN_BOOKINGS, true);
                map.put(Feature.RETURNS, false);
                map.put(Feature.TRANSFERS, false);
                map.put(Feature.BARCODES, false);
                map.put(Feature.SERIAL_TRACKING, false);
                map.put(Feature.QUALITY_TESTS, false);
            }
            case FLOWER_DECOR, TRADE_SPAREPARTS -> {
                map.put(Feature.SALES, true);
                map.put(Feature.PURCHASING, true);
                map.put(Feature.IMPORT_EXPORT, true);
                map.put(Feature.RETURNS, true);
                map.put(Feature.TRANSFERS, true);
                map.put(Feature.BARCODES, true);
                map.put(Feature.APPOINTMENTS, false);
                map.put(Feature.WALK_IN_BOOKINGS, false);
            }
        }
        return map;
    }
}
