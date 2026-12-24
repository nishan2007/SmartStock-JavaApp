package gy.deckers.studio;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import publishing.Publication;
import publishing.PublicationLargeFiles;
import services.HeatingSettings;
import services.LanApiClient.SublimationCatalog;
import services.LanApiClient.SublimationTemplate;

import javax.swing.JButton;
import javax.swing.SwingUtilities;
import java.awt.image.BufferedImage;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class SublimationSheetTest {
    @TempDir Path directory;

    @Test void productSaveReachesAnotherWorkstationAndRejectsStaleEdits() throws Exception {
        var server = new SharedPublicationLibraryTest.Server();
        SharedPublicationLibrary.Transport transport = request -> {
            var reply = server.send(request);
            if ("LIST".equals(request.get("action").getAsString())) {
                reply.addProperty("defaultStoreId", 7);
                reply.add("stores", new com.google.gson.JsonArray());
                for (var entry : reply.getAsJsonArray("templates")) {
                    entry.getAsJsonObject().addProperty("storageStoreId", 7);
                    entry.getAsJsonObject().addProperty("ownerStoreId", 7);
                }
            }
            return reply;
        };
        var first = new SharedPublicationLibrary(directory.resolve("first"), "SUBLIMATION", transport);
        var second = new SharedPublicationLibrary(directory.resolve("second"), "SUBLIMATION", transport);
        var item = new SublimationItemTemplates.ServerItem(3, 7);
        var remote = new SublimationItemTemplates.ServerItem(3, 7);
        var cup = template("22", "9", "CM");
        var design = SublimationSheet.from(cup, 3).document(cup);
        Path local = directory.resolve("Sublimation item 3.sspub");
        PublicationLargeFiles.write(local, design);
        String original = StudioDocumentSave.observe(local);
        var missing = item.resolve(first);
        java.nio.file.Files.copy(local, missing.file());
        assertThrows(java.io.IOException.class, () -> SublimationItemTemplates.open(item.resolve(first)));
        assertEquals(1, SublimationItemTemplates.append(item.resolve(first), design).document().pages.size());
        first.saveSublimationItem(design, item, "", () -> true);
        var editor = onEdt(() -> {
            var picker = new SublimationPanel((id, store) -> new SublimationItemTemplates.ServerItem(id, store).resolve(first),
                    () -> new SublimationCatalog(List.of(cup), false, false, 7));
            var panel = selectorControl(picker, "editor", BusinessCardsPanel.class);
            var shared = BusinessCardsPanel.class.getDeclaredField("shared");
            shared.setAccessible(true);
            shared.set(panel, first);
            var active = BusinessCardsPanel.class.getDeclaredField("sharedActive");
            active.setAccessible(true);
            active.setBoolean(panel, true);
            var online = SublimationPanel.class.getDeclaredField("online");
            online.setAccessible(true);
            online.setBoolean(picker, true);
            var apply = SublimationPanel.class.getDeclaredMethod("applyCatalog", SublimationCatalog.class);
            apply.setAccessible(true);
            apply.invoke(picker, new SublimationCatalog(List.of(cup), false, false, 7));
            selectorControl(picker, "openTemplate", JButton.class).doClick(0);
            return panel;
        });
        awaitIdle(editor);
        var other = SublimationItemTemplates.open(remote.resolve(second));
        other.document().pages.get(0).name = "Updated on second computer";
        second.saveSublimationItem(other.document(), remote, other.revision(), () -> true);
        onEdt(() -> {
            assertTrue(editor.isSublimationItem(3));
            assertEquals(1, editor.output().pages.size());
            var picker = (SublimationPanel) editor.getParent();
            var showPicker = SublimationPanel.class.getDeclaredMethod("showPicker");
            showPicker.setAccessible(true);
            showPicker.invoke(picker);
            selectorControl(picker, "create", JButton.class).doClick(0);
            return null;
        });
        awaitIdle(editor);
        onEdt(() -> {
            assertTrue(editor.isSublimationItem(3));
            assertEquals("Updated on second computer", editor.output().pages.get(0).name);
            assertEquals(2, editor.output().pages.size());
            editor.saveChanges();
            return null;
        });
        awaitIdle(editor);
        assertEquals(original, StudioDocumentSave.observe(local));
        var opened = SublimationItemTemplates.open(remote.resolve(second));
        assertEquals(List.of(opened.file()), second.files());
        assertEquals(2, opened.document().pages.size());
        assertEquals(1, SublimationItemTemplates.resumePage(opened.document()));
        var older = SublimationItemTemplates.open(item.resolve(first));
        SublimationItemTemplates.appendPage(opened.document());
        second.saveSublimationItem(opened.document(), remote, opened.revision(), () -> true);
        assertThrows(java.io.IOException.class, () ->
                first.saveSublimationItem(older.document(), item, older.revision(), () -> true));
        assertEquals(3, SublimationItemTemplates.open(item.resolve(first)).document().pages.size());
        assertEquals(1, server.heads.size());
        var fresh = new SublimationItemTemplates.ServerItem(24, 7);
        var blank = SublimationItemTemplates.append(fresh.resolve(first), design);
        assertEquals("", blank.revision());
        assertEquals(1, blank.document().pages.size());
        first.saveSublimationItem(blank.document(), fresh, "", () -> true);
        assertEquals(1, SublimationItemTemplates.open(fresh.resolve(second)).document().pages.size());
        onEdt(() -> {
            editor.saveAsFile("Named shared copy", directory, true);
            return null;
        });
        awaitIdle(editor);
        second.refresh();
        assertEquals(3, second.files().size());
        assertTrue(second.files().stream().anyMatch(path -> second.label(path).startsWith("Named shared copy")));
        assertFalse(java.nio.file.Files.exists(directory.resolve("Named shared copy.sspub")));
        assertThrows(java.io.IOException.class, () ->
                new SublimationItemTemplates.ServerItem(3, 8).resolve(first));
        server.fail = true;
        assertThrows(java.io.IOException.class, () -> item.resolve(first));
        assertEquals(original, StudioDocumentSave.observe(local));
    }

    @Test void onlyCheckedCupDesignsShareLetterSheetsAtActualSize() throws Exception {
        var cup = template("22", "9", "CM");
        var source = SublimationSheet.from(cup, 3).document(cup);
        for (int i = 2; i <= 4; i++) {
            var page = new Publication.Page();
            page.name = "Design " + i;
            source.pages.add(page);
        }
        var pair = onEdt(() -> {
            var options = new PublicationPrintOptions(source, 0);
            options.pages.get(0).setSelected(false);
            options.pages.get(2).setSelected(false);
            return options.selection(source);
        });
        assertEquals(List.of("Design 2", "Design 4"), pair.pages.stream().map(page -> page.name).toList());
        assertEquals(1, pair.print.quantity);
        assertEquals(226, pair.width, .001);
        assertEquals(96, pair.height, .001);
        assertEquals(2, publishing.SheetLayout.pack(pair.width, pair.height, pair.print).capacity());
        assertEquals(1, new publishing.PublicationRenderer(pair).sheets());
        var three = PublicationPrintOptions.select(source, List.of(0, 1, 3), false, false);
        assertEquals(2, new publishing.PublicationRenderer(three).sheets());
        assertFalse(source.print.mixPages);
        assertEquals(4, source.pages.size());
    }
    @Test void oversizedTransferPreviewsOnTabloidWithoutChangingTheSavedLetterTemplate() throws Exception {
        var item = template("9.75", "9.8", "IN");
        var design = SublimationSheet.from(item, 3).document(item);
        var preview = onEdt(() -> {
            var editor = new BusinessCardsPanel(false, false, false, false, () -> {});
            editor.createSublimation(design);
            var result = editor.printOutput();
            assertEquals(215.9, editor.output().print.width, .001);
            return result;
        });
        assertEquals(253.65, preview.width, .001);
        assertEquals(254.92, preview.height, .001);
        assertEquals(279.4, preview.print.width, .001);
        assertEquals(431.8, preview.print.height, .001);
        assertEquals(1, new publishing.PublicationRenderer(preview).sheets());
        assertEquals(215.9, design.print.width, .001);
    }

    @Test void newAndLegacySublimationSheetsMatchLetterPrinterPaper() throws Exception {
        var template = template("20", "8", "CM");
        var design = SublimationSheet.from(template, 3).document(template);
        assertEquals(215.9, design.print.width, .001);
        assertEquals(279.4, design.print.height, .001);
        design.print.width = 210;
        design.print.height = 297;
        var job = onEdt(() -> {
            var editor = new BusinessCardsPanel(false, false, false, false, () -> {});
            editor.createSublimation(design);
            var field = BusinessCardsPanel.class.getDeclaredField("paper");
            field.setAccessible(true);
            var paper = (javax.swing.JComboBox<?>) field.get(editor);
            assertEquals("Letter", paper.getSelectedItem());
            var output = editor.printOutput();
            paper.setSelectedItem("A4");
            assertEquals(297, editor.printOutput().print.height, .001);
            return output;
        });
        assertEquals(206, job.width, .001);
        assertEquals(86, job.height, .001);
        var letter = new java.awt.print.Paper();
        letter.setSize(612, 792);
        letter.setImageableArea(9, 9, 594, 774);
        var page = new java.awt.print.PageFormat();
        page.setPaper(letter);
        PublicationPrinting.requireFits(job, page);
    }

    @Test void finishedAndBleedBoxesUsePhysicalSizesAndTheRedOutlineIsOptional() throws Exception {
        var template = template("2", "1", "IN");
        var sheet = SublimationSheet.from(template, 3);
        assertNotNull(sheet);
        assertEquals(50.8, sheet.width(), 0.001);
        assertEquals(31.4, sheet.pageHeight(), 0.001);
        for (boolean guide : new boolean[]{true, false}) {
            Path file = directory.resolve("bottle-" + guide + ".pdf");
            Publication artwork = sheet.document(template);
            artwork.pages.add(new Publication.Page());
            BannerDocuments.pdf(artwork, file, 0, 1, guide, Map.of());
            try (var pdf = PDDocument.load(file.toFile())) {
                assertEquals(2, pdf.getNumberOfPages());
                var page = pdf.getPage(0);
                var trim = page.getTrimBox();
                assertEquals(144, trim.getWidth(), 0.001);
                assertEquals(72, trim.getHeight(), 0.001);
                assertEquals(3 * SublimationSheet.POINTS_PER_MM, trim.getLowerLeftX(), 0.001);
                assertEquals(3 * SublimationSheet.POINTS_PER_MM, trim.getLowerLeftY(), 0.001);
                assertEquals(56.8 * SublimationSheet.POINTS_PER_MM, page.getBleedBox().getWidth(), 0.001);
                assertEquals(31.4 * SublimationSheet.POINTS_PER_MM, page.getBleedBox().getHeight(), 0.001);
                var image = new PDFRenderer(pdf).renderImageWithDPI(0, 144);
                int pixel = image.getRGB(17, image.getHeight() / 2);
                assertEquals(guide, ((pixel >> 16) & 0xff) > (pixel & 0xff) + 30);
            }
        }
    }

    @Test void changingBleedKeepsFinishedSizeAndArtworkPlacementOnEveryDesign() {
        assertNull(SublimationSheet.from(template("10", "8", "OZ"), 3));
        assertNull(SublimationSheet.from(template(null, "8", "CM"), 3));
        assertNull(SublimationSheet.from(template("0", "8", "CM"), 3));
        var template = template("20", "8", "CM");
        Publication document = SublimationSheet.from(template, 3).document(template);
        document.pages.add(new Publication.Page());
        for (var page : document.pages) page.objects.add(new Publication.Element());
        Publication updated = SublimationSheet.withBleed(document, 5);
        assertEquals(200, updated.width - 2 * updated.sublimationBleed, 0.001);
        assertEquals(80, updated.height - 2 * updated.sublimationBleed, 0.001);
        for (var page : updated.pages) {
            assertEquals(7, page.objects.get(0).x, 0.001);
            assertEquals(7, page.objects.get(0).y, 0.001);
        }
        assertEquals(3, document.sublimationBleed);
    }

    @Test void sharedEditorReopensAndAddsArtworkPagesToTheSameTemplate() throws Exception {
        var preset = new HeatingSettings(45, HeatingSettings.Pressure.KG, new BigDecimal("2.50"),
                new BigDecimal("195"), HeatingSettings.TemperatureUnit.C, HeatingSettings.Machine.HEAT_PRESS_3D,
                HeatingSettings.Wrap.VACUUM);
        var template = new SublimationTemplate(3, 7L, "Two Tone Glass Water Bottle", "Blue", "Blue",
                new BigDecimal("20"), new BigDecimal("8"), "CM", new HeatingSettings[]{null, preset});
        var original = onEdt(() -> {
            var editor = new BusinessCardsPanel(false, false, false, false, () -> {});
            editor.createSublimation(SublimationSheet.from(template, 3).document(template));
            editor.insertImageLayer(new StudioImageFile.Loaded(null, new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB), "logo"));
            editor.saveAsFile("Bottle designs", directory, false);
            return editor;
        });
        awaitIdle(original);
        Path file = directory.resolve("Bottle designs.sspub");
        var reopened = onEdt(() -> {
            var editor = new BusinessCardsPanel(false, false, false, false, () -> {});
            editor.openDocument(file);
            return editor;
        });
        awaitIdle(reopened);
        var addPage = BusinessCardsPanel.class.getDeclaredField("addPageCommand");
        addPage.setAccessible(true);
        onEdt(() -> {
            assertEquals("CM", reopened.output().displayUnit);
            ((JButton) addPage.get(reopened)).doClick();
            reopened.insertImageLayer(new StudioImageFile.Loaded(null, new BufferedImage(64, 32, BufferedImage.TYPE_INT_ARGB), "wrap"));
            reopened.saveChanges();
            return null;
        });
        awaitIdle(reopened);
        Publication saved = PublicationLargeFiles.read(file, directory.resolve("assets"));
        assertEquals(3, saved.sublimationBleed);
        assertEquals(List.of("Design 1", "Design 2"), saved.pages.stream().map(page -> page.name).toList());
        assertEquals(2, saved.assetIds().size());
        assertArrayEquals(new HeatingSettings[]{null, preset}, saved.sublimationHeatingPresets);
        onEdt(() -> {
            var table = SublimationHeatSettings.table(saved.sublimationHeatingPresets);
            assertEquals(1, table.getRowCount());
            assertEquals(2, table.getValueAt(0, 0));
            assertEquals("195 °C", table.getValueAt(0, 3));
            assertEquals("2.5 kg", table.getValueAt(0, 5));
            return null;
        });
        assertTrue(saved.pages.stream().allMatch(page -> page.objects.size() == 1));
        assertNotEquals(saved.pages.get(0).objects.get(0).width, saved.pages.get(1).objects.get(0).width);
    }

    @Test void equivalentVariantSizesShareOneTemplateAndDifferentSizesRemainSeparate() {
        var blue = template("2.000", "1", "IN");
        var red = new SublimationTemplate(3, 8L, blue.product(), "Red", "Red",
                new BigDecimal("5.08"), new BigDecimal("2.54"), "CM");
        var tall = new SublimationTemplate(3, 9L, blue.product(), "Tall", "Black",
                blue.height(), blue.width(), blue.unit());
        var unknown = new SublimationTemplate(3, 10L, blue.product(), "Clear", "Clear", null, null, null);
        var groups = SublimationTemplateGroup.group(List.of(blue, red, tall, unknown));
        assertEquals(3, groups.size());
        assertEquals(List.of(blue, red), groups.get(0).variants());
        assertEquals("Blue + 1 more", groups.get(0).toString());
        assertEquals("Blue, Red", groups.get(0).variantNames());
        assertEquals(List.of(tall), groups.get(1).variants());
        assertEquals(List.of(unknown), groups.get(2).variants());
    }

    @Test void catalogUnitsOutsideTheEditorUnitListKeepTheirPhysicalSize() {
        var template = template("0.2", "0.1", "M");
        Publication document = SublimationSheet.from(template, 3).document(template);
        assertEquals("MM", document.displayUnit);
        assertEquals(206, document.width, .001);
        assertEquals(106, document.height, .001);
    }

    @Test void unlinkedProductProofOffersADraftWithoutEnablingTheProductionLink() throws Exception {
        onEdt(() -> {
            var panel = new SublimationPanel();
            var online = SublimationPanel.class.getDeclaredField("online");
            online.setAccessible(true);
            online.setBoolean(panel, true);
            var template = template("10", "3.25", "IN");
            var apply = SublimationPanel.class.getDeclaredMethod("applyCatalog", SublimationCatalog.class);
            apply.setAccessible(true);
            apply.invoke(panel, new SublimationCatalog(List.of(template), false, false, 1));
            var support = SublimationPanel.class.getDeclaredField("setupSupported");
            support.setAccessible(true);
            support.setBoolean(panel, true);
            var editor = selectorControl(panel, "editor", BusinessCardsPanel.class);
            editor.createSublimation(SublimationSheet.from(template, 3).document(template));
            var productProof = BusinessCardsPanel.class.getDeclaredMethod("showSublimationProof", boolean.class);
            productProof.setAccessible(true);
            productProof.invoke(editor, true);

            assertFalse(editor.isVisible());
            assertTrue(selectorControl(panel, "showOptions", javax.swing.JToggleButton.class).isSelected());
            var rect = List.of(new publishing.SublimationSurface.Point(0, 0),
                    new publishing.SublimationSurface.Point(1, 0), new publishing.SublimationSurface.Point(1, 1),
                    new publishing.SublimationSurface.Point(0, 1));
            var view = new publishing.SublimationSurface.View("Front", "a".repeat(64), 0, 1,
                    rect.subList(0, 2), List.of(rect.get(3), rect.get(2)), rect);
            var surface = new publishing.SublimationSurface("band", "Ceramic print band",
                    publishing.SublimationSurface.Kind.FLAT, 254, 82.55, 3, true, rect, rect,
                    List.of(), List.of(view), false);
            var setup = new services.LanApiClient.SublimationSetup(1, List.of(surface), Map.of());
            var setSetup = SublimationPanel.class.getDeclaredMethod("setSetup",
                    services.LanApiClient.SublimationSetup.class, String.class);
            setSetup.setAccessible(true);
            setSetup.invoke(panel, setup, null);

            assertTrue(selectorControl(panel, "previewDesign", JButton.class).isEnabled());
            assertFalse(selectorControl(panel, "link", JButton.class).isEnabled());
            assertNull(editor.output().sublimationSurface);
            return null;
        });
    }

    @Test void selectorShowsOneRowPerItemSizeAndPrintAreaAndFindsEveryColor() throws Exception {
        onEdt(() -> {
            var panel = new SublimationPanel();
            var online = SublimationPanel.class.getDeclaredField("online");
            online.setAccessible(true);
            online.setBoolean(panel, true);
            var apply = SublimationPanel.class.getDeclaredMethod("applyCatalog", SublimationCatalog.class);
            apply.setAccessible(true);
            var width = new BigDecimal("8.75");
            var height = new BigDecimal("4.5");
            var black = new SublimationTemplate(3, 28L, "Kids water bottle", "Black", "Black", width, height, "IN", null, "11oz");
            var blue = new SublimationTemplate(3, 29L, black.product(), "Blue", "Blue", width, height, "IN", null, " 11OZ ");
            var pink = new SublimationTemplate(3, 30L, black.product(), "Pink", "Pink", width, height, "IN", null, "16oz");
            var red = new SublimationTemplate(3, 31L, black.product(), "Red", "Red", width, new BigDecimal("5"), "IN", null, "11oz");
            var otherItem = new SublimationTemplate(4, 32L, black.product(), "Clear", "Clear", width, height, "IN", null, "11oz");
            var catalog = new SublimationCatalog(List.of(black, blue, pink, red, otherItem), false, false, 0);
            apply.invoke(panel, catalog);

            var table = selectorControl(panel, "templates", javax.swing.JTable.class);
            var search = selectorControl(panel, "search", javax.swing.JTextField.class);
            var mockupVariants = selectorControl(panel, "mockupVariants", javax.swing.JComboBox.class);
            var bleed = selectorControl(panel, "bleed", javax.swing.JSpinner.class);
            assertEquals(4, table.getRowCount());
            assertEquals("Kids water bottle · 11oz · 2 variants share this template", table.getValueAt(0, 0));
            assertEquals("8.75 × 4.5 in", table.getValueAt(0, 1));
            assertEquals(2, mockupVariants.getItemCount());
            mockupVariants.setSelectedIndex(1);
            bleed.setValue(5.0);

            search.setText("#29");
            assertEquals(1, table.getRowCount());
            assertEquals(2, mockupVariants.getItemCount());
            assertEquals(1, mockupVariants.getSelectedIndex());
            assertEquals(5.0, bleed.getValue());
            apply.invoke(panel, catalog);
            assertEquals(1, mockupVariants.getSelectedIndex());

            search.setText("16oz");
            assertEquals(1, table.getRowCount());
            assertEquals(1, mockupVariants.getItemCount());
            assertEquals("Kids water bottle · 16oz · Pink · #30", table.getValueAt(0, 0));
            return null;
        });
    }

    @Test void returningToPickerRefreshesPreviouslyLoadedSizes() throws Exception {
        var picker = onEdt(() -> {
            var panel = new SublimationPanel(null, () -> new SublimationCatalog(
                    List.of(template("5", "8", "IN")), false, false, 7));
            var online = SublimationPanel.class.getDeclaredField("online");
            online.setAccessible(true);
            online.setBoolean(panel, true);
            var apply = SublimationPanel.class.getDeclaredMethod("applyCatalog", SublimationCatalog.class);
            apply.setAccessible(true);
            apply.invoke(panel, new SublimationCatalog(List.of(template("4", "6", "IN")), false, false, 7));
            panel.open();
            return panel;
        });
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (onEdt(() -> selectorControl(picker, "loading", Boolean.class))
                && System.nanoTime() < deadline) Thread.sleep(20);
        assertEquals("5 × 8 in", onEdt(() -> selectorControl(picker, "templates", javax.swing.JTable.class).getValueAt(0, 1)));
    }

    @Test void bothActionsAskBeforeStartingAnUnsizedItemAndSaveTheFinishedArea() throws Exception {
        var blank = new SublimationTemplate(24, 51L, "Photo slate", "Black", null, null, null, null);
        for (String invalid : List.of("", "-1", "0", "1.2345", "NaN", "200"))
            assertThrows(IllegalArgumentException.class, () -> SublimationSizeDialog.measured(blank, invalid, "8", "IN", 3));
        for (String button : List.of("openTemplate", "create")) {
            Path file = directory.resolve(button).resolve("Sublimation item 24.sspub");
            var saved = new java.util.concurrent.atomic.AtomicReference<SublimationTemplate>();
            var catalog = new SublimationCatalog(List.of(blank), false, true, 7);
            var picker = onEdt(() -> {
                var panel = new SublimationPanel((item, store) -> new SublimationItemTemplates.Destination(file, null), () -> catalog);
                var online = SublimationPanel.class.getDeclaredField("online");
                online.setAccessible(true);
                online.setBoolean(panel, true);
                var apply = SublimationPanel.class.getDeclaredMethod("applyCatalog", SublimationCatalog.class);
                apply.setAccessible(true);
                apply.invoke(panel, catalog);
                panel.sizeWriter = (store, before, sized) -> {
                    assertEquals(7, store);
                    assertEquals(blank, before);
                    saved.set(sized);
                };
                panel.sizePrompt = (item, margin) -> null;
                selectorControl(panel, button, JButton.class).doClick(0);
                return panel;
            });
            var editor = selectorControl(picker, "editor", BusinessCardsPanel.class);
            awaitIdle(editor);
            assertNull(saved.get());
            assertFalse(java.nio.file.Files.exists(file));
            onEdt(() -> {
                assertFalse(editor.isVisible());
                picker.sizePrompt = (item, margin) -> SublimationSizeDialog.measured(item, "9.75", "8", "IN", margin);
                selectorControl(picker, button, JButton.class).doClick(0);
                return null;
            });
            awaitIdle(editor);
            assertNotNull(saved.get());
            assertEquals(51L, saved.get().variantId());
            assertEquals(new BigDecimal("9.75"), saved.get().width());
            assertEquals(9.75 * 25.4 + 6, onEdt(() -> editor.output().width), .001);
            assertEquals(1, onEdt(() -> editor.output().pages.size()));
        }
    }

    @Test void selectorOpensSizedNonBottleTemplateInTheDesignerWithoutProductProofSetup() throws Exception {
        Path itemFile = directory.resolve("Sublimation item 23.sspub");
        var live = new java.util.concurrent.atomic.AtomicReference<SublimationCatalog>();
        var editor = onEdt(() -> {
            var panel = new SublimationPanel((item, location) -> {
                assertEquals(23, item);
                return new SublimationItemTemplates.Destination(itemFile, null);
            }, live::get);
            var apply = SublimationPanel.class.getDeclaredMethod("applyCatalog", SublimationCatalog.class);
            apply.setAccessible(true);
            var online = SublimationPanel.class.getDeclaredField("online");
            online.setAccessible(true);
            online.setBoolean(panel, true);
            var plaque = new SublimationTemplate(23, 72L, "Plaque", "Curved top", null,
                    new BigDecimal("5"), new BigDecimal("8"), "IN");
            var slate = new SublimationTemplate(24, null, "Photo slate", null, null, null, null, null);
            live.set(new SublimationCatalog(List.of(template("20", "8", "CM"), plaque, slate), false, false, 0));
            apply.invoke(panel, live.get());
            var table = selectorControl(panel, "templates", javax.swing.JTable.class);
            var create = selectorControl(panel, "create", JButton.class);
            var search = selectorControl(panel, "search", javax.swing.JTextField.class);
            var bleed = selectorControl(panel, "bleed", javax.swing.JSpinner.class);
            var itemEditor = selectorControl(panel, "editor", BusinessCardsPanel.class);

            assertEquals(3, table.getRowCount());
            assertEquals("Needs size", table.getValueAt(2, 1));
            table.setRowSelectionInterval(2, 2);
            assertTrue(create.isEnabled());
            panel.sizePrompt = (item, margin) -> SublimationSizeDialog.measured(item, "5", "8", "IN", margin);
            search.setText("Curved");
            assertEquals(1, table.getRowCount());
            assertEquals("5 × 8 in", table.getValueAt(0, 1));
            assertTrue(create.isEnabled());
            assertEquals(3.0, bleed.getValue());
            bleed.setValue(5.0);
            assertEquals("137 × 213.2 mm", selectorControl(panel, "sheetSize", javax.swing.JLabel.class).getText());
            create.doClick(0);
            return itemEditor;
        });
        awaitIdle(editor);
        var outputStarted = new java.util.concurrent.atomic.AtomicBoolean();
        onEdt(() -> {
            var design = editor.output();
            assertTrue(editor.isVisible());
            assertEquals("Design 1", design.pages.get(0).name);
            assertEquals(5.0, design.sublimationBleed);
            assertEquals(137, design.width, .001);
            assertEquals(213.2, design.height, .001);
            assertNull(design.sublimationSurface);
            var border = SublimationSheet.printableOutline(design).getBounds2D();
            assertEquals(5, border.getX(), .001);
            assertEquals(127, border.getWidth(), .001);
            editor.insertImageLayer(new StudioImageFile.Loaded(null,
                    new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB), "Artwork"));
            var saveBeforeOutput = BusinessCardsPanel.class.getDeclaredMethod("afterSavingSublimationItem", Runnable.class);
            saveBeforeOutput.setAccessible(true);
            saveBeforeOutput.invoke(editor, (Runnable)() -> outputStarted.set(java.nio.file.Files.isRegularFile(itemFile)));
            return null;
        });
        awaitIdle(editor);
        assertTrue(outputStarted.get());
        var saved = PublicationLargeFiles.read(itemFile, directory.resolve("assets"));
        var originalArt = saved.pages.get(0).objects.get(0);
        var updated = template("6", "9", "IN");
        var opened = SublimationItemTemplates.append(new SublimationItemTemplates.Destination(itemFile, null),
                SublimationSheet.from(updated, 3).document(updated));
        assertEquals(itemFile.toAbsolutePath(), opened.file());
        assertEquals(158.4, opened.document().width, .001);
        assertEquals(234.6, opened.document().height, .001);
        assertEquals(List.of("Design 1", "Design 2"), opened.document().pages.stream().map(page -> page.name).toList());
        var resizedArt = opened.document().pages.get(0).objects.get(0);
        assertEquals(originalArt.asset, resizedArt.asset);
        assertEquals(originalArt.width, resizedArt.width);
        assertEquals(originalArt.x - 2, resizedArt.x, .001);
        assertTrue(opened.document().pages.get(1).objects.isEmpty());

        var picker = (SublimationPanel) editor.getParent();
        var showPicker = SublimationPanel.class.getDeclaredMethod("showPicker");
        showPicker.setAccessible(true);
        var pageSelector = BusinessCardsPanel.class.getDeclaredField("pages");
        pageSelector.setAccessible(true);
        onEdt(() -> {
            showPicker.invoke(picker);
            selectorControl(picker, "openTemplate", JButton.class).doClick(0);
            return null;
        });
        awaitIdle(editor);
        onEdt(() -> {
            assertEquals(1, editor.output().pages.size());
            showPicker.invoke(picker);
            selectorControl(picker, "create", JButton.class).doClick(0);
            return null;
        });
        awaitIdle(editor);
        onEdt(() -> {
            var pages = (javax.swing.JComboBox<?>) pageSelector.get(editor);
            assertEquals(2, pages.getItemCount());
            assertEquals(1, pages.getSelectedIndex());
            pages.setSelectedIndex(0);
            editor.saveChanges();
            return null;
        });
        awaitIdle(editor);
        String savedRevision = StudioDocumentSave.observe(itemFile);
        for (int i = 0; i < 2; i++) {
            onEdt(() -> {
                editor.resetSublimation();
                showPicker.invoke(picker);
                selectorControl(picker, "openTemplate", JButton.class).doClick(0);
                return null;
            });
            awaitIdle(editor);
            onEdt(() -> {
                assertTrue(editor.isVisible());
                var design = editor.output();
                assertEquals(2, design.pages.size());
                assertEquals(0, design.sublimationResumePage);
                assertEquals(5.0, design.sublimationBleed);
                assertEquals(originalArt.asset, design.pages.get(0).objects.get(0).asset);
                return null;
            });
        }
        assertEquals(savedRevision, StudioDocumentSave.observe(itemFile));
        var revised = new SublimationTemplate(23, 72L, "Plaque", "Curved top", null,
                new BigDecimal("15"), new BigDecimal("22"), "CM");
        live.set(new SublimationCatalog(List.of(revised), false, false, 0));
        onEdt(() -> {
            showPicker.invoke(picker);
            selectorControl(picker, "openTemplate", JButton.class).doClick(0);
            return null;
        });
        awaitIdle(editor);
        onEdt(() -> {
            var design = editor.output();
            assertEquals(160, design.width, .001);
            assertEquals(230, design.height, .001);
            assertEquals(5.0, design.sublimationBleed);
            assertEquals(2, design.pages.size());
            var art = design.pages.get(0).objects.get(0);
            assertEquals(originalArt.x, art.x, .001);
            assertEquals(originalArt.width, art.width, .001);
            assertEquals(savedRevision, StudioDocumentSave.observe(itemFile));
            editor.saveChanges();
            return null;
        });
        awaitIdle(editor);
        assertEquals(160, PublicationLargeFiles.read(itemFile, directory.resolve("assets")).width, .001);
    }

    private static <T> T selectorControl(SublimationPanel panel, String name, Class<T> type) throws Exception {
        var field = SublimationPanel.class.getDeclaredField(name);
        field.setAccessible(true);
        return type.cast(field.get(panel));
    }

    private static SublimationTemplate template(String width, String height, String unit) {
        return new SublimationTemplate(3, 7L, "Two Tone Glass Water Bottle", "Blue", "Blue",
                width == null ? null : new BigDecimal(width), new BigDecimal(height), unit);
    }

    private static void awaitIdle(BusinessCardsPanel editor) throws Exception {
        var working = BusinessCardsPanel.class.getDeclaredField("working");
        working.setAccessible(true);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (onEdt(() -> working.getBoolean(editor)) && System.nanoTime() < deadline) Thread.sleep(20);
        assertFalse(onEdt(() -> working.getBoolean(editor)));
    }

    private static <T> T onEdt(java.util.concurrent.Callable<T> task) throws Exception {
        var result = new java.util.concurrent.FutureTask<>(task);
        SwingUtilities.invokeAndWait(result);
        return result.get();
    }
}
