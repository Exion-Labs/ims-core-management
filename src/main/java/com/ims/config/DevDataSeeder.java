package com.ims.config;

import com.ims.config.tenant.TenantContext;
import com.ims.entitlement.spi.EntitlementAdminPort;
import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.entitlement.spi.Feature;
import com.ims.fulfillment.application.AppointmentService;
import com.ims.identity.spi.TenantProvisioningPort;
import com.ims.identity.spi.TenantReadPort;
import com.ims.catalog.application.PartCategoryService;
import com.ims.catalog.application.PartService;
import com.ims.catalog.spi.CatalogReadPort;
import com.ims.common.audit.AuditContext;
import com.ims.partner.application.CompanyService;
import com.ims.stock.application.StockLocationService;
import com.ims.stock.application.StockService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Seeds two demo tenants (Tenant A on STARTER, Tenant B on PRO) and sample catalog & stock data
 * so login, multi-tenant isolation, RBAC, and the Part Catalog can be explored immediately.
 */
@Component
public class DevDataSeeder implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(DevDataSeeder.class);

    private final TenantProvisioningPort tenantProvisioningPort;
    private final TenantReadPort tenantReadPort;
    private final EntitlementAdminPort entitlementAdminPort;
    private final EntitlementFacade entitlementFacade;
    private final PartCategoryService categoryService;
    private final PartService partService;
    private final StockLocationService stockLocationService;
    private final StockService stockService;
    private final CompanyService companyService;
    private final AppointmentService appointmentService;
    private final CatalogReadPort catalogReadPort;

    public DevDataSeeder(
            TenantProvisioningPort tenantProvisioningPort,
            TenantReadPort tenantReadPort,
            EntitlementAdminPort entitlementAdminPort,
            EntitlementFacade entitlementFacade,
            PartCategoryService categoryService,
            PartService partService,
            StockLocationService stockLocationService,
            StockService stockService,
            CompanyService companyService,
            AppointmentService appointmentService,
            CatalogReadPort catalogReadPort
    ) {
        this.tenantProvisioningPort = tenantProvisioningPort;
        this.tenantReadPort = tenantReadPort;
        this.entitlementAdminPort = entitlementAdminPort;
        this.entitlementFacade = entitlementFacade;
        this.categoryService = categoryService;
        this.partService = partService;
        this.stockLocationService = stockLocationService;
        this.stockService = stockService;
        this.companyService = companyService;
        this.appointmentService = appointmentService;
        this.catalogReadPort = catalogReadPort;
    }

    @Override
    public void run(String... args) {
        AuditContext.runWith(AuditContext.Snapshot.systemJob("DevDataSeeder"), this::runSeed);
    }

    private void runSeed() {
        entitlementAdminPort.ensureDefaultPlansSeeded();

        if (!tenantReadPort.existsBySlug("acme-robotics")) {
            TenantProvisioningPort.AuthTokensResponse acme = tenantProvisioningPort.registerTenant(new TenantProvisioningPort.ProvisionTenantCommand(
                    "Acme Robotics Ltd",
                    "acme-robotics",
                    "admin@acme-robotics.dev",
                    "Alice Vance",
                    "Password123!",
                    "LKR",
                    "America/New_York",
                    "PRO",
                    "TRADE_SPAREPARTS"
            ), true);
            log.info("Seeded Demo Tenant B (TRADE_SPAREPARTS): admin@acme-robotics.dev / Password123!");

            seedAcmeCatalog(acme.tenantId());
            seedSampleAppointments(acme.tenantId());
        } else {
            tenantReadPort.findBySlug("acme-robotics").ifPresent(t -> {
                ensureBusinessSampleItems(t.id());
                seedSampleAppointments(t.id());
            });
        }

        if (!tenantReadPort.existsBySlug("luxe-salon")) {
            TenantProvisioningPort.AuthTokensResponse salon = tenantProvisioningPort.registerTenant(new TenantProvisioningPort.ProvisionTenantCommand(
                    "Luxe Hair & Beauty Salon",
                    "luxe-salon",
                    "admin@luxe-salon.dev",
                    "Maya Perera",
                    "Password123!",
                    "LKR",
                    "Asia/Colombo",
                    "PRO",
                    "SALON"
            ), true);
            log.info("Seeded Sample Salon Tenant (SALON): admin@luxe-salon.dev / Password123!");
            seedSalonCatalog(salon.tenantId());
            seedSampleSalonAppointments(salon.tenantId());
        } else {
            tenantReadPort.findBySlug("luxe-salon").ifPresent(t -> {
                seedSalonCatalog(t.id());
                seedSampleSalonAppointments(t.id());
            });
        }

        if (!tenantReadPort.existsBySlug("nordic-labs")) {
            TenantProvisioningPort.AuthTokensResponse nordic = tenantProvisioningPort.registerTenant(new TenantProvisioningPort.ProvisionTenantCommand(
                    "Nordic Sensor Labs",
                    "nordic-labs",
                    "admin@nordic-labs.dev",
                    "Erik Lindqvist",
                    "Password123!",
                    "LKR",
                    "Europe/Stockholm",
                    "STARTER",
                    "TRADE_SPAREPARTS"
            ), true);
            log.info("Seeded Demo Tenant A (TRADE_SPAREPARTS): admin@nordic-labs.dev / Password123!");
            ensureBusinessSampleItems(nordic.tenantId());
        } else {
            tenantReadPort.findBySlug("nordic-labs").ifPresent(t -> ensureBusinessSampleItems(t.id()));
        }

        // Also seed sample appointments on any other existing tenant that has APPOINTMENTS enabled
        for (TenantReadPort.TenantSummary t : tenantReadPort.findAll()) {
            if (!"acme-robotics".equals(t.slug()) && !"nordic-labs".equals(t.slug()) && !"luxe-salon".equals(t.slug())) {
                seedSampleAppointments(t.id());
            }
        }
    }

    private void seedSampleAppointments(UUID tenantId) {
        TenantContext.runAs(tenantId, () -> {
            if (!entitlementFacade.getEffectiveForTenant(tenantId).isEnabled(Feature.APPOINTMENTS)) {
                return;
            }
            long existingCount = appointmentService.searchAppointments(
                    null, null, null, null, null, true, PageRequest.of(0, 1)
            ).getTotalElements();
            if (existingCount > 0) {
                return;
            }

            List<CompanyService.CompanyView> customers = new ArrayList<>(
                    companyService.searchCompanies(null, null, null, true, true, PageRequest.of(0, 20)).getContent()
            );

            String[][] defaultCustomers = {
                    {"Marcus Vance Enterprises", "CUST-MV"},
                    {"Nexus Logistics Co.", "CUST-NL"},
                    {"Apex Mechatronics", "CUST-AM"},
                    {"Vanguard Robotics", "CUST-VR"},
                    {"Orbital Dynamics", "CUST-OD"},
                    {"Kestrel Manufacturing", "CUST-KM"},
                    {"Helios Automation", "CUST-HA"},
                    {"Titan Industrial", "CUST-TI"}
            };

            if (customers.size() < 6) {
                String baseCurrency = tenantReadPort.getCurrentTenantBaseCurrency();
                for (String[] dc : defaultCustomers) {
                    boolean exists = companyService.searchCompanies(dc[0], null, null, null, null, PageRequest.of(0, 5))
                            .getContent().stream()
                            .anyMatch(c -> c.name().equalsIgnoreCase(dc[0]));
                    if (!exists) {
                        var created = companyService.createCompany(new CompanyService.CreateCompanyCommand(
                                dc[0], dc[1], "Sample customer for appointments", null, null, null, null,
                                baseCurrency, false, false, true, false, true,
                                "DUE_ON_RECEIPT", null, false, null, false
                        ));
                        customers.add(created);
                    }
                }
            }

            if (customers.isEmpty()) {
                return;
            }

            String[] services = {
                    "Actuator Assembly Inspection",
                    "Vendor Onboarding Review",
                    "Inbound Stock Receiving",
                    "Safety Sensor Calibration",
                    "BOM Revision Sign-off",
                    "Controller Firmware Flash",
                    "Return Merchandise Audit",
                    "Dispatch Manifest Check",
                    "Quarterly Parts Audit",
                    "Custom Bracket Prototype",
                    "SLA & Dispatch Sync",
                    "Annual Maintenance Plan",
                    "Servo Motor Diagnostics",
                    "Warehouse Cycle Count",
                    "QA Tolerance Verification",
                    "Supplier Compliance Check"
            };
            String[] leads = {"Elena Rostova", "David Chen", "Samir Patel", "Maya Lin", "Lucas Weber"};
            String[] locations = {
                    "Bay 4 · North Wing",
                    "Conf Room B",
                    "Dock 2 · Warehouse A",
                    "Line 3 · Assembly",
                    "Virtual · Teams",
                    "Lab 2 · Firmware",
                    "QA Bench 1",
                    "Dock 1 · Outbound",
                    "Warehouse B",
                    "Lab 1 · R&D"
            };

            ZoneId zone = tenantReadPort.findById(tenantId)
                    .map(TenantReadPort.TenantSummary::timezone)
                    .map(tz -> {
                        try {
                            return ZoneId.of(tz);
                        } catch (Exception ignored) {
                            return ZoneId.of("UTC");
                        }
                    })
                    .orElse(ZoneId.of("UTC"));

            Instant now = Instant.now().truncatedTo(ChronoUnit.MINUTES);
            LocalDate today = ZonedDateTime.ofInstant(now, zone).toLocalDate();

            // 30 sample appointments:
            //   0..3   -> Today within next 5 hours (Red)
            //   4..7   -> Today later / 6+ hours out (Orange)
            //   8..9   -> Today (1 Attended/Gray, 1 Completed/Green)
            //   10..21 -> Next 6 days (Weekly - mix of Scheduled/Yellow, Attended, Completed)
            //   22..29 -> Other days (-4..-1 and +8..+12 - mix of Completed, Scheduled, 1 Cancelled)
            int[] dayOffsets = {
                    0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                    1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6,
                    -3, -2, -1, 8, 9, 10, 11, 12
            };
            int[] hourOffsetsFromNow = {1, 2, 3, 4, 6, 7, 8, 9};
            int[] generalHours = {9, 10, 11, 13, 14, 15, 16, 17};

            for (int i = 0; i < 30; i++) {
                var customer = customers.get(i % customers.size());
                String service = services[i % services.length];
                String lead = leads[i % leads.length];
                String location = locations[i % locations.length];
                Instant scheduledAt;

                if (i < 8) {
                    scheduledAt = now.plus(hourOffsetsFromNow[i], ChronoUnit.HOURS);
                } else if (i < 10) {
                    scheduledAt = ZonedDateTime.of(today, LocalTime.of(i == 8 ? 10 : 9, i == 8 ? 30 : 0), zone).toInstant();
                } else {
                    LocalDate targetDate = today.plusDays(dayOffsets[i]);
                    int hour = generalHours[i % generalHours.length];
                    int minute = (i % 2 == 0) ? 0 : 30;
                    scheduledAt = ZonedDateTime.of(targetDate, LocalTime.of(hour, minute), zone).toInstant();
                }

                var created = appointmentService.createAppointment(new AppointmentService.CreateAppointmentCommand(
                        customer.id(),
                        null,
                        null,
                        service,
                        null,
                        null,
                        scheduledAt,
                        (i % 3 == 0) ? 90 : ((i % 2 == 0) ? 60 : 45),
                        lead,
                        location,
                        "Scheduled " + service.toLowerCase() + " for " + customer.name() + ". Verify checklist and sign-off logs.",
                        null
                ));

                if (i == 8 || i == 12 || i == 17) {
                    appointmentService.updateStatus(
                            created.id(),
                            new AppointmentService.UpdateAppointmentStatusCommand("ARRIVED", "Client arrived")
                    );
                } else if (i == 9 || i == 14 || i == 20 || i == 22 || i == 23 || i == 24) {
                    appointmentService.updateStatus(
                            created.id(),
                            new AppointmentService.UpdateAppointmentStatusCommand("COMPLETED", "Completed on schedule")
                    );
                } else if (i == 29) {
                    appointmentService.updateStatus(
                            created.id(),
                            new AppointmentService.UpdateAppointmentStatusCommand("CANCELLED", "Customer rescheduled")
                    );
                }
            }

            log.info("Seeded 30 sample appointments for tenant {}", tenantId);
        });
    }

    /** Service SKU, name, duration, buffer and price for the sample salon. */
    private record SalonService(String sku, String name, int durationMins, int bufferMins, String price) {}

    private static final List<SalonService> SALON_SERVICES = List.of(
            new SalonService("SVC-001", "Precision Haircut & Blowdry", 45, 10, "3500"),
            new SalonService("SVC-002", "Keratin Smoothing Treatment", 120, 15, "18500"),
            new SalonService("SVC-003", "Balayage Color Refresh", 150, 15, "16000"),
            new SalonService("SVC-004", "Bridal Makeup Trial", 90, 15, "12000"),
            new SalonService("SVC-005", "Hydrating Facial Session", 60, 10, "6000"),
            new SalonService("SVC-006", "Manicure & Gel Polish", 45, 5, "4000")
    );

    private void seedSalonCatalog(UUID tenantId) {
        TenantContext.runAs(tenantId, () -> {
            if (catalogReadPort.countParts() > 0) {
                return;
            }
            var servicesCat = categoryService.createCategory(new PartCategoryService.CreateCategoryCommand(
                    "Salon Services", "Bookable hair, beauty, and nail services", null, false, null, "scissors"
            ));
            for (SalonService s : SALON_SERVICES) {
                partService.createPart(new PartService.CreatePartCommand(
                        s.sku(), s.name(), null, servicesCat.id(),
                        "A", null, null, "service", null,
                        true, false, false, false, false, false, true, true,
                        Map.of("sellingPrice", new BigDecimal(s.price())), List.of(),
                        "SERVICE", s.durationMins(), s.bufferMins()
                ));
            }

            var shelf = stockLocationService.createLocation(new StockLocationService.CreateLocationCommand(
                    "Retail Shelf", "Products for sale to clients", null, "SHELF", false, false, "LOC-SALON-01"
            ));
            var retailCat = categoryService.createCategory(new PartCategoryService.CreateCategoryCommand(
                    "Retail Products", "Shampoo, serum, and styling products", null, false, shelf.id(), "package"
            ));
            String[][] products = {
                    {"RTL-001", "Moisture Shampoo 300ml", "2200", "1400", "24"},
                    {"RTL-002", "Argan Hair Serum 100ml", "3800", "2500", "12"}
            };
            for (String[] p : products) {
                var product = partService.createPart(new PartService.CreatePartCommand(
                        p[0], p[1], null, retailCat.id(),
                        "A", null, null, "pcs", new BigDecimal("5"),
                        true, false, false, false, false, true, true, false,
                        Map.of("sellingPrice", new BigDecimal(p[2]), "costPrice", new BigDecimal(p[3])), List.of()
                ));
                stockService.createStock(new StockService.CreateStockCommand(
                        product.id(), shelf.id(), new BigDecimal(p[4]),
                        null, null, "OK", null, new BigDecimal(p[3]), tenantReadPort.getCurrentTenantBaseCurrency(),
                        null, false, null, "Initial stock seed"
                ));
            }
            log.info("Seeded sample salon services and products for tenant {}", tenantId);
        });
    }

    private void seedSampleSalonAppointments(UUID tenantId) {
        TenantContext.runAs(tenantId, () -> {
            if (!entitlementFacade.getEffectiveForTenant(tenantId).isEnabled(Feature.APPOINTMENTS)) {
                return;
            }
            long existingCount = appointmentService.searchAppointments(
                    null, null, null, null, null, true, PageRequest.of(0, 1)
            ).getTotalElements();
            if (existingCount > 0) {
                return;
            }

            String baseCurrency = tenantReadPort.getCurrentTenantBaseCurrency();
            String[][] salonClients = {
                    {"Nadeesha Silva", "CLI-NS"},
                    {"Dilini Fernando", "CLI-DF"},
                    {"Kavindi Jayawardena", "CLI-KJ"},
                    {"Tharushi Perera", "CLI-TP"}
            };
            List<CompanyService.CompanyView> clients = new ArrayList<>();
            for (String[] sc : salonClients) {
                var existing = companyService.searchCompanies(sc[0], null, null, null, null, PageRequest.of(0, 5))
                        .getContent().stream().filter(c -> c.name().equalsIgnoreCase(sc[0])).findFirst();
                if (existing.isPresent()) {
                    clients.add(existing.get());
                } else {
                    clients.add(companyService.createCompany(new CompanyService.CreateCompanyCommand(
                            sc[0], sc[1], "Registered salon client", null, null, null, null,
                            baseCurrency, false, false, true, false, true,
                            "DUE_ON_RECEIPT", null, false, null, false
                    )));
                }
            }

            boolean walkInEnabled = entitlementFacade.getEffectiveForTenant(tenantId).isEnabled(Feature.WALK_IN_BOOKINGS);
            Instant now = Instant.now().truncatedTo(ChronoUnit.MINUTES);
            List<UUID> serviceIds = SALON_SERVICES.stream()
                    .map(s -> catalogReadPort.findFirstPartByIpn(s.sku()))
                    .flatMap(Optional::stream)
                    .filter(p -> p.isService() && p.active() && p.salable())
                    .map(CatalogReadPort.PartSummary::id)
                    .toList();
            if (serviceIds.isEmpty()) {
                return;
            }
            String[] stylists = {"Maya Perera", "Amaya Silva", "Ruwani Dias", "Nethmi Jaya"};
            String[] chairs = {"Chair 1", "Chair 2", "Color Bar", "Suite A", "Spa Room 1", "Nail Bar"};
            int[] hourOffsets = {1, 2, 3, -1, 5, 24, 26, 48};
            String[][] walkIns = {
                    {"Sanduni Wijesinghe", "077-555-0142"},
                    {"Kasun Bandara", "071-555-0198"},
                    {"Ishara Gunasekara", "076-555-0117"}
            };

            for (int i = 0; i < hourOffsets.length; i++) {
                boolean useWalkIn = walkInEnabled && (i == 1 || i == 4 || i == 6);
                UUID customerId = useWalkIn ? null : clients.get(i % clients.size()).id();
                String guestName = useWalkIn ? walkIns[i % walkIns.length][0] : null;
                String guestPhone = useWalkIn ? walkIns[i % walkIns.length][1] : null;
                List<AppointmentService.AppointmentServiceInput> booked = new ArrayList<>();
                booked.add(new AppointmentService.AppointmentServiceInput(
                        serviceIds.get(i % serviceIds.size()), null, null, null));
                if (i % 3 == 0) {
                    booked.add(new AppointmentService.AppointmentServiceInput(
                            serviceIds.get((i + 4) % serviceIds.size()), null, null, null));
                }

                var created = appointmentService.createAppointment(new AppointmentService.CreateAppointmentCommand(
                        customerId,
                        guestName,
                        guestPhone,
                        null,
                        null,
                        null,
                        now.plus(hourOffsets[i], ChronoUnit.HOURS),
                        null,
                        stylists[i % stylists.length],
                        chairs[i % chairs.length],
                        null,
                        booked
                ));

                if (i == 3) {
                    appointmentService.updateStatus(
                            created.id(),
                            new AppointmentService.UpdateAppointmentStatusCommand("COMPLETED", "Service finished")
                    );
                } else if (i == 0) {
                    appointmentService.updateStatus(
                            created.id(),
                            new AppointmentService.UpdateAppointmentStatusCommand("ARRIVED", "Client checked in at reception")
                    );
                }
            }

            log.info("Seeded {} sample salon appointments for tenant {}", hourOffsets.length, tenantId);
        });
    }

    private void ensureBusinessSampleItems(UUID tenantId) {
        TenantContext.runAs(tenantId, () -> {
            var existingCats = categoryService.listCategories();
            boolean hasPosCategory = existingCats.stream().anyMatch(c -> "POS & Hardware".equalsIgnoreCase(c.name()));
            if (hasPosCategory) {
                return;
            }

            var mainWarehouse = stockLocationService.listLocations().stream()
                    .filter(l -> !l.structural())
                    .findFirst()
                    .orElseGet(() -> stockLocationService.createLocation(new StockLocationService.CreateLocationCommand(
                            "Main Storefront & Warehouse",
                            "Primary stockroom and retail shelf storage",
                            null,
                            "WAREHOUSE",
                            false,
                            false,
                            "LOC-MAIN-01"
                    )));

            var posCat = categoryService.createCategory(new PartCategoryService.CreateCategoryCommand(
                    "POS & Hardware", "Point of sale terminals, scanners, and printers", null, false, mainWarehouse.id(), "box"
            ));
            var scannersCat = categoryService.createCategory(new PartCategoryService.CreateCategoryCommand(
                    "Barcode Scanners", "Handheld 1D/2D and desktop barcode scanners", posCat.id(), false, mainWarehouse.id(), "qr-code"
            ));
            var printersCat = categoryService.createCategory(new PartCategoryService.CreateCategoryCommand(
                    "Receipt & Label Printers", "Thermal receipt and shipping label printers", posCat.id(), false, mainWarehouse.id(), "printer"
            ));
            var suppliesCat = categoryService.createCategory(new PartCategoryService.CreateCategoryCommand(
                    "Packaging & Supplies", "Boxes, thermal paper rolls, and shipping labels", null, false, mainWarehouse.id(), "package"
            ));
            var labelsCat = categoryService.createCategory(new PartCategoryService.CreateCategoryCommand(
                    "Thermal Rolls & Labels", "Direct thermal and thermal transfer consumables", suppliesCat.id(), false, mainWarehouse.id(), "tag"
            ));

            var scanner1 = partService.createPart(new PartService.CreatePartCommand(
                    "SCN-001",
                    "Wireless 2D QR & Barcode Scanner",
                    "Bluetooth & 2.4GHz USB cordless handheld scanner with charging cradle",
                    scannersCat.id(),
                    "A", null, null, "pcs", new BigDecimal("15"),
                    true, false, false, true, true, true, true, false,
                    Map.of(), List.of()
            ));
            stockService.createStock(new StockService.CreateStockCommand(
                    scanner1.id(), mainWarehouse.id(), new BigDecimal("42"),
                    null, "BATCH-2026-10", "OK", null, new BigDecimal("68.00"), "LKR", "Retail Box", false, null, "Initial stock seed"
            ));

            var printer1 = partService.createPart(new PartService.CreatePartCommand(
                    "PRT-001",
                    "80mm Thermal Receipt Printer (USB/LAN)",
                    "High-speed 250mm/s auto-cutter POS receipt printer",
                    printersCat.id(),
                    "A", null, null, "pcs", new BigDecimal("10"),
                    true, false, false, true, true, true, true, false,
                    Map.of(), List.of()
            ));
            stockService.createStock(new StockService.CreateStockCommand(
                    printer1.id(), mainWarehouse.id(), new BigDecimal("6"),
                    null, "BATCH-2026-11", "OK", null, new BigDecimal("115.00"), "LKR", "Box", false, null, "Low stock seed"
            ));

            var paperRoll = partService.createPart(new PartService.CreatePartCommand(
                    "SUP-001",
                    "Thermal Receipt Paper Rolls 80x80mm (Box of 50)",
                    "BPA-free high sensitivity thermal paper rolls",
                    labelsCat.id(),
                    "A", null, null, "box", new BigDecimal("20"),
                    true, false, false, true, false, true, true, false,
                    Map.of(), List.of()
            ));
            stockService.createStock(new StockService.CreateStockCommand(
                    paperRoll.id(), mainWarehouse.id(), new BigDecimal("85"),
                    null, "LOT-PAPER-01", "OK", null, new BigDecimal("34.50"), "LKR", "Carton", false, null, "Initial stock seed"
            ));

            var shippingLabels = partService.createPart(new PartService.CreatePartCommand(
                    "SUP-002",
                    "4x6 Direct Thermal Shipping Labels (Roll of 500)",
                    "Perforated self-adhesive fanfold/roll labels for courier waybills",
                    labelsCat.id(),
                    "A", null, null, "roll", new BigDecimal("30"),
                    true, false, false, true, false, true, true, false,
                    Map.of(), List.of()
            ));
            stockService.createStock(new StockService.CreateStockCommand(
                    shippingLabels.id(), mainWarehouse.id(), new BigDecimal("18"),
                    null, "LOT-LBL-09", "OK", null, new BigDecimal("9.20"), "LKR", "Roll", false, null, "Below min stock seed"
            ));

            partService.createPart(new PartService.CreatePartCommand(
                    "POS-001",
                    "Heavy-Duty 16\" Cash Drawer (RJ11)",
                    "5-bill / 8-coin removable tray steel cash register drawer",
                    posCat.id(),
                    "A", null, null, "pcs", new BigDecimal("8"),
                    true, false, false, true, false, true, true, false,
                    Map.of(), List.of()
            ));
        });
    }

    private void seedAcmeCatalog(java.util.UUID tenantId) {
        TenantContext.runAs(tenantId, () -> {
            var electronics = categoryService.createCategory(new PartCategoryService.CreateCategoryCommand(
                    "Electronics", "Root structural category for electronic components", null, true, null, "cpu"
            ));
            var passives = categoryService.createCategory(new PartCategoryService.CreateCategoryCommand(
                    "Passives", "Passive surface-mount components", electronics.id(), false, null, "layers"
            ));
            var capacitors = categoryService.createCategory(new PartCategoryService.CreateCategoryCommand(
                    "Capacitors", "MLCC, tantalum, and electrolytic capacitors", passives.id(), false, null, "zap"
            ));
            var resistors = categoryService.createCategory(new PartCategoryService.CreateCategoryCommand(
                    "Resistors", "Precision thin-film and thick-film resistors", passives.id(), false, null, "sliders"
            ));
            var mcus = categoryService.createCategory(new PartCategoryService.CreateCategoryCommand(
                    "Microcontrollers", "32-bit ARM Cortex MCUs", electronics.id(), false, null, "cpu"
            ));

            var capTpl = partService.createParameterTemplate(new PartService.CreateParameterTemplateCommand(
                    "Capacitance", "F", "Nominal capacitance in Farads", null, false, capacitors.id()
            ));
            var resTpl = partService.createParameterTemplate(new PartService.CreateParameterTemplateCommand(
                    "Resistance", "Ohm", "Nominal DC resistance in Ohms", null, false, resistors.id()
            ));
            var voltTpl = partService.createParameterTemplate(new PartService.CreateParameterTemplateCommand(
                    "Voltage Rating", "V", "Maximum rated DC voltage", null, false, passives.id()
            ));
            var pkgTpl = partService.createParameterTemplate(new PartService.CreateParameterTemplateCommand(
                    "Package", null, "SMD footprint package", "0402,0603,0805,1206,LQFP-48", false, null
            ));

            var baseCap = partService.createPart(new PartService.CreatePartCommand(
                    "CAP-001",
                    "MLCC Capacitor Family X7R",
                    "Base template for X7R ceramic capacitors",
                    capacitors.id(),
                    "A", null, null, "pcs", new BigDecimal("500"),
                    true, false, false, true, false, true, false, false,
                    Map.of("series", "X7R"),
                    List.of(new PartService.InitialParameterInput(voltTpl.id(), "25 V"))
            ));

            partService.createPart(new PartService.CreatePartCommand(
                    "CAP-002",
                    "MLCC 4.7uF 25V 0402 X7R",
                    "Decoupling ceramic capacitor 4.7uF",
                    capacitors.id(),
                    "A", null, baseCap.id(), "pcs", new BigDecimal("1000"),
                    true, false, false, true, false, true, false, false,
                    Map.of(),
                    List.of(
                            new PartService.InitialParameterInput(capTpl.id(), "4.7 uF"),
                            new PartService.InitialParameterInput(voltTpl.id(), "25 V"),
                            new PartService.InitialParameterInput(pkgTpl.id(), "0402")
                    )
            ));

            partService.createPart(new PartService.CreatePartCommand(
                    "CAP-003",
                    "MLCC 10uF 16V 0603 X5R",
                    "Bulk rail bypass capacitor 10uF",
                    capacitors.id(),
                    "A", null, baseCap.id(), "pcs", new BigDecimal("500"),
                    true, false, false, true, false, true, false, false,
                    Map.of(),
                    List.of(
                            new PartService.InitialParameterInput(capTpl.id(), "10 uF"),
                            new PartService.InitialParameterInput(voltTpl.id(), "16 V"),
                            new PartService.InitialParameterInput(pkgTpl.id(), "0603")
                    )
            ));

            partService.createPart(new PartService.CreatePartCommand(
                    "RES-001",
                    "Thin Film Resistor 10kOhm 0.1% 0402",
                    "Precision pull-up / divider resistor",
                    resistors.id(),
                    "A", null, null, "pcs", new BigDecimal("2000"),
                    true, false, false, true, false, true, false, false,
                    Map.of(),
                    List.of(
                            new PartService.InitialParameterInput(resTpl.id(), "10 kOhm"),
                            new PartService.InitialParameterInput(pkgTpl.id(), "0402")
                    )
            ));

            partService.createPart(new PartService.CreatePartCommand(
                    "MCU-001",
                    "STM32G474RET6 Mixed-Signal MCU",
                    "170 MHz Cortex-M4F microcontroller for motor control assembly",
                    mcus.id(),
                    "A", null, null, "pcs", new BigDecimal("50"),
                    true, false, false, true, true, true, false, false,
                    Map.of(),
                    List.of(
                            new PartService.InitialParameterInput(voltTpl.id(), "3.3 V"),
                            new PartService.InitialParameterInput(pkgTpl.id(), "LQFP-48")
                    )
            ));
        });
    }
}
