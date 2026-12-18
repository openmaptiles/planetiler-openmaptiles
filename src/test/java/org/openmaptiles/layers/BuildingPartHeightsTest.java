package org.openmaptiles.layers;

import static com.onthegomap.planetiler.TestUtils.rectangle;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.onthegomap.planetiler.VectorTile;
import com.onthegomap.planetiler.config.Arguments;
import com.onthegomap.planetiler.config.PlanetilerConfig;
import com.onthegomap.planetiler.geo.GeoUtils;
import com.onthegomap.planetiler.geo.GeometryException;
import com.onthegomap.planetiler.reader.SimpleFeature;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.geom.util.AffineTransformation;
import org.openmaptiles.OpenMapTilesProfile;

class BuildingPartHeightsTest extends AbstractLayerTest {
  private final OpenMapTilesProfile enabled = new OpenMapTilesProfile(translations,
    PlanetilerConfig.from(Arguments.of(Map.of(
      "building_hide_outlines_with_parts", "true",
      "building_infer_min_heights", "true"
    ))), stats);

  private VectorTile.Feature feature(Polygon source, Polygon tile, Map<String, Object> tags) {
    var input = SimpleFeature.create(GeoUtils.worldToLatLonCoords(
      AffineTransformation.scaleInstance(0x1p-22, 0x1p-22).translate(0.5, 0.5).transform(source)), tags,
      OpenMapTilesProfile.OSM_SOURCE, null, 0);
    var collector = featureCollectorFactory.get(input);
    enabled.processFeature(input, collector);
    var building = collector.iterator().next();
    assertFalse(building.getAttrsAtZoom(13).containsKey("_footprint"));
    return new VectorTile.Feature(Building.LAYER_NAME, 0, VectorTile.encodeGeometry(tile),
      new HashMap<>(building.getAttrsAtZoom(14)), 0);
  }

  private VectorTile.Feature outline(Polygon shape, int height) {
    return feature(shape, shape, Map.of("building", "yes", "height", height));
  }

  private VectorTile.Feature part(Polygon shape, int height) {
    return feature(shape, shape, Map.of("building:part", "yes", "height", height));
  }

  private List<VectorTile.Feature> render(VectorTile.Feature... features) throws GeometryException {
    var result = enabled.postProcessLayerFeatures(Building.LAYER_NAME, 14, List.of(features));
    for (var item : result) {
      assertFalse(item.tags().containsKey("_footprint"));
      assertFalse(item.tags().containsKey("_part"));
    }
    return result;
  }

  private static int base(VectorTile.Feature item) {
    return ((Number) item.tags().get("render_min_height")).intValue();
  }

  @Test
  void stackedPartsStartAtThePreviousRoof() throws GeometryException {
    // Like 30 Rockefeller Plaza. All features also have the same ID.
    var bottom = part(rectangle(10, 40), 45);
    var middle = part(rectangle(10, 32), 125);
    var top = part(rectangle(10, 20), 133);
    var outline = outline(rectangle(10, 40), 260);
    render(top, outline, bottom, middle);
    assertEquals(true, outline.tags().get("hide_3d"));
    assertEquals(0, base(bottom));
    assertEquals(45, base(middle));
    assertEquals(125, base(top));
  }

  @Test
  void twoTowersOnOnePodium() throws GeometryException {
    // Like One Rincon Hill. Both towers together cover less than half of the outline.
    var podium = feature(rectangle(10, 40), rectangle(10, 40), Map.of("building", "yes", "building:levels", 5));
    var first = part(rectangle(10, 20), 165);
    var second = part(rectangle(30, 40), 195);
    render(podium, first, second);
    assertNull(podium.tags().get("hide_3d"));
    assertEquals(19, base(first));
    assertEquals(19, base(second));
  }

  @ParameterizedTest
  @ValueSource(strings = {"min_height", "building:min_height", "min_level", "building:min_level"})
  void respectsExplicitZero(String key) throws GeometryException {
    var shape = rectangle(10, 20);
    var tower = feature(shape, shape, Map.of("building:part", "yes", "height", 165, key, "0"));
    render(outline(rectangle(10, 40), 19), tower);
    assertEquals(0, base(tower));
  }

  @Test
  void untaggedHeightIsNotASupport() throws GeometryException {
    var tower = part(rectangle(10, 20), 165);
    var shape = rectangle(10, 40);
    render(feature(shape, shape, Map.of("building", "yes")), tower);
    assertEquals(0, base(tower));
  }

  @Test
  void noInferenceFromAmbiguousPodiums() throws GeometryException {
    var tower = part(rectangle(10, 20), 165);
    render(outline(rectangle(10, 40), 19), outline(rectangle(10, 45), 20), tower);
    assertEquals(0, base(tower));
  }

  @Test
  void aHiddenPartIsNotAnOutline() throws GeometryException {
    var hidden = part(rectangle(10, 40), 30);
    hidden.tags().put("hide_3d", true);
    var top = part(rectangle(10, 20), 165);
    render(hidden, part(rectangle(10, 40), 19), top);
    assertEquals(0, base(top));
  }

  // True overhang rounded away, no shared wall in the tile, and a rounding error on a shared wall.
  @ParameterizedTest
  @CsvSource({"9.99609375, 10, 10, 0", "10, 10.0625, 10.0625, 0", "10, 9.9375, 10, 11"})
  void checkBothFootprints(double sourceX, double tileX, double tileY, int expected) throws GeometryException {
    var tower = feature(rectangle(sourceX, 10, 20, 20), rectangle(tileX, tileY, 20, 20),
      Map.of("building:part", "yes", "height", 99));
    var old = tower.geometry();
    var result = render(outline(rectangle(10, 40), 11), tower);
    assertEquals(expected, base(tower));
    assertEquals(old, result.get(1).geometry());
  }

  @Test
  void skipTheWholeGroupOnAnInternalConflict() throws GeometryException {
    var first = part(rectangle(10, 20), 60);
    var second = part(rectangle(10, 15, 19, 25), 70);
    render(outline(rectangle(10, 40), 19), first, second);
    assertEquals(0, base(first));
    assertEquals(0, base(second));
  }

  @Test
  void skipsTileEdges() throws GeometryException {
    var tower = part(rectangle(0, 10), 165);
    render(outline(rectangle(0, 30), 19), tower);
    assertEquals(0, base(tower));
  }

  // A second overlap with the podium rules out the change. A rounded corner by itself is safe.
  @ParameterizedTest
  @CsvSource({"10, 0", "12, 19"})
  void neighboringWalls(double y, int expected) throws GeometryException {
    var tower = part(rectangle(10, 20), 165);
    var neighbor = feature(rectangle(20, y, 25, 18), rectangle(19.9375, y, 25, 18),
      Map.of("building", "yes", "height", 103));
    render(outline(rectangle(10, 40), 19), neighbor, tower);
    assertEquals(expected, base(tower));
  }

  @Test
  void tiedSupportsAreAmbiguous() throws GeometryException {
    var tower = part(rectangle(10, 20), 165);
    render(outline(rectangle(10, 40), 165), part(rectangle(10, 40), 19), part(rectangle(10, 32), 19), tower);
    assertEquals(0, base(tower));
  }

  @Test
  void requiresBothOptions() {
    for (var option : List.of("building_hide_outlines_with_parts", "building_infer_min_heights")) {
      var other = new OpenMapTilesProfile(translations, PlanetilerConfig.from(Arguments.of(option, "true")), stats);
      var source = SimpleFeature.create(GeoUtils.worldToLatLonCoords(rectangle(0.25, 0.26)),
        Map.of("building:part", "yes", "height", 165), OpenMapTilesProfile.OSM_SOURCE, null, 0);
      var features = featureCollectorFactory.get(source);
      other.processFeature(source, features);
      assertFalse(features.iterator().next().getAttrsAtZoom(14).containsKey("_footprint"));
    }
  }
}
