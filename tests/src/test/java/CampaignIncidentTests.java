import arc.*;
import arc.files.*;
import arc.math.geom.*;
import arc.util.*;
import arc.util.serialization.*;
import mindustry.content.*;
import mindustry.content.CampaignStars.Mode;
import mindustry.core.GameState.State;
import mindustry.game.EventType.*;
import mindustry.gen.*;
import mindustry.io.*;
import mindustry.type.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;

import java.util.stream.*;

import static mindustry.Vars.*;
import static org.junit.jupiter.api.Assertions.*;

public class CampaignIncidentTests{
    static JsonValue definitions;

    @BeforeAll static void init(){
        ApplicationTests.launchApplication();
        Core.settings.setJson(JsonIO.json);
        definitions = new JsonReader().parse(Core.files.internal("campaign-incidents.json"));
    }

    @BeforeEach void setup(){
        logic.reset();
        Time.setDeltaProvider(() -> 1f);
    }

    @AfterEach void cleanup(){
        logic.reset();
        player = null;
    }

    static Stream<Arguments> missions(){
        return Stream.of(Planets.serpulo, Planets.erekir)
            .flatMap(planet -> CampaignStars.mainLevels(planet).list().stream())
            .flatMap(preset -> Stream.of(Mode.values()).map(mode -> Arguments.of(preset.name, mode)));
    }

    void start(SectorPreset preset, Mode mode){
        CampaignStars.loadMission(preset, mode);
        logic.play();
    }

    void trigger(SectorPreset preset){
        var event = definitions.get(preset.name);
        if(event.has("wave")){
            state.wave = event.getInt("wave");
        }else{
            state.rules.tags.put("stars.elapsed", Float.toString(event.getFloat("after") - 1));
        }
        CampaignIncidents.update();
        assertTrue(CampaignIncidents.hud().isEmpty());
        if(event.has("wave")){
            state.wave++;
        }else{
            state.rules.tags.put("stars.elapsed", event.getString("after"));
        }
        CampaignIncidents.update();
        assertFalse(CampaignIncidents.hud().isEmpty());
    }

    void reload(){
        var file = Fi.tempFile("incident-test");
        try{
            SaveIO.write(file);
            SaveIO.load(file);
            state.set(State.playing);
        }finally{
            file.delete();
        }
    }

    void expire(){
        state.rules.tags.put("stars.elapsed", state.rules.tags.get("incident.end"));
        CampaignIncidents.update();
        assertTrue(CampaignIncidents.hud().isEmpty());
    }

    void choose(int option){
        Reflect.invoke(CampaignIncidents.class, "choose", new Object[]{option}, int.class);
    }

    void approach(){
        int point = state.rules.tags.getInt("incident.point");
        float x = Point2.x(point) * tilesize, y = Point2.y(point) * tilesize;
        if(player == null || player.dead()){
            player = Player.create();
            player.team(state.rules.defaultTeam);
            player.unit(UnitTypes.alpha.spawn(player.team(), x, y));
        }
        player.unit().set(x, y);
    }

    void tick(int frames){
        for(int i = 0; i < frames; i++) CampaignStars.update();
    }

    @ParameterizedTest(name = "{0} {1}") @MethodSource("missions")
    void everyMissionTriggersOnceAndExpires(String name, Mode mode){
        var preset = content.sector(name);
        start(preset, mode);
        var team = state.rules.defaultTeam.rules();
        float build = team.buildSpeedMultiplier, units = team.unitBuildSpeedMultiplier;
        trigger(preset);
        var event = definitions.get(name);
        assertEquals(event.getFloat("duration"), state.rules.tags.getFloat("incident.end") - CampaignStars.elapsed(), 0.001f);
        expire();
        assertEquals(build, team.buildSpeedMultiplier, 0.0001f);
        assertEquals(units, team.unitBuildSpeedMultiplier, 0.0001f);
        state.wave++;
        tick(2);
        assertTrue(CampaignIncidents.hud().isEmpty());
        assertTrue(state.rules.tags.getBool("incident.done"));
    }

    @Test void engineerChoiceSurvivesReloadAndCannotBeReplacedByStock(){
        start(SectorPresets.groundZero, Mode.NORMAL);
        trigger(SectorPresets.groundZero);
        var team = state.rules.defaultTeam;
        float base = team.rules().buildSpeedMultiplier;
        team.core().items.set(Items.copper, 29);
        choose(0);
        assertEquals(29, team.core().items.get(Items.copper));
        assertFalse(state.rules.tags.getBool("incident.claimed"));
        team.core().items.set(Items.copper, 100);
        team.core().items.set(Items.graphite, 0);
        choose(0);
        tick(75);
        float end = state.rules.tags.getFloat("incident.end");
        reload();
        choose(1);
        choose(0);
        assertEquals(70, team.core().items.get(Items.copper));
        assertEquals(0, team.core().items.get(Items.graphite));
        assertEquals(end, state.rules.tags.getFloat("incident.end"));
        assertEquals(base * 1.25f, team.rules().buildSpeedMultiplier, 0.0001f);
        assertTrue(CampaignIncidents.hud().contains(Core.bundle.get("incident.crew.claimed")));
        expire();
        assertEquals(base, team.rules().buildSpeedMultiplier, 0.0001f);
    }

    @Test void erekirStockGoesToBerylliumAndCannotBeReclaimed(){
        start(SectorPresets.onset, Mode.NORMAL);
        trigger(SectorPresets.onset);
        var team = state.rules.defaultTeam;
        team.core().items.set(Items.beryllium, 50);
        team.core().items.set(Items.graphite, 0);
        choose(1);
        reload();
        tick(4);
        choose(1);
        assertEquals(75, team.core().items.get(Items.beryllium));
        assertEquals(10, team.core().items.get(Items.graphite));
        assertTrue(CampaignIncidents.hud().isEmpty());
    }

    @Test void stockCannotOverfillAnIncineratingCore(){
        start(SectorPresets.groundZero, Mode.NORMAL);
        trigger(SectorPresets.groundZero);
        var core = state.rules.defaultTeam.core();
        state.rules.coreIncinerates = true;
        core.items.set(Items.copper, core.storageCapacity - 1);
        core.items.set(Items.graphite, core.storageCapacity);
        choose(1);
        assertEquals(core.storageCapacity, core.items.get(Items.copper));
        assertEquals(core.storageCapacity, core.items.get(Items.graphite));
    }

    @Test void salvageRespectsEachItemCapacityAndDoesNotRefreshOnReload(){
        start(SectorPresets.frozenForest, Mode.NORMAL);
        trigger(SectorPresets.frozenForest);
        var core = state.rules.defaultTeam.core();
        state.rules.coreIncinerates = true;
        core.items.set(Items.copper, core.storageCapacity);
        core.items.set(Items.graphite, core.storageCapacity - 2);
        approach();
        tick(302);
        assertEquals(core.storageCapacity, core.items.get(Items.copper));
        assertEquals(core.storageCapacity, core.items.get(Items.graphite));
        reload();
        assertEquals(1, state.rules.tags.getInt("incident.collected"));
        assertEquals(core.storageCapacity, state.rules.defaultTeam.core().items.get(Items.graphite));
    }

    @Test void salvagePersistsPartialHoldAndStopsAtThreeBatches(){
        start(SectorPresets.frozenForest, Mode.NORMAL);
        trigger(SectorPresets.frozenForest);
        var team = state.rules.defaultTeam;
        team.core().items.set(Items.copper, 0);
        team.core().items.set(Items.graphite, 0);
        for(int batch = 1; batch <= 3; batch++){
            approach();
            tick(120);
            int point = state.rules.tags.getInt("incident.point");
            reload();
            assertEquals(point, state.rules.tags.getInt("incident.point"));
            assertEquals(2f, state.rules.tags.getFloat("incident.held"), 0.01f);
            approach();
            tick(182);
            assertEquals(batch, state.rules.tags.getInt("incident.collected"));
            assertEquals(20 * batch, team.core().items.get(Items.copper));
            assertEquals(8 * batch, team.core().items.get(Items.graphite));
        }
        reload();
        tick(400);
        assertEquals(60, team.core().items.get(Items.copper));
        assertEquals(24, team.core().items.get(Items.graphite));
        assertTrue(CampaignIncidents.hud().isEmpty());
    }

    @Test void relayRequiresContinuousPresenceAndGrantsOnlyOneWindow(){
        start(SectorPresets.saltFlats, Mode.NORMAL);
        trigger(SectorPresets.saltFlats);
        var team = state.rules.defaultTeam;
        float base = team.rules().buildSpeedMultiplier;
        approach();
        tick(420);
        player.unit().x += 10 * tilesize;
        tick(1);
        assertEquals(0f, state.rules.tags.getFloat("incident.held"));
        approach();
        tick(180);
        assertEquals(base, team.rules().buildSpeedMultiplier);
        tick(422);
        assertEquals(base * 1.25f, team.rules().buildSpeedMultiplier, 0.0001f);
        float end = state.rules.tags.getFloat("incident.end");
        reload();
        approach();
        tick(620);
        assertEquals(end, state.rules.tags.getFloat("incident.end"));
        assertEquals(base * 1.25f, team.rules().buildSpeedMultiplier, 0.0001f);
        assertTrue(CampaignIncidents.hud().contains(Core.bundle.get("incident.relay.claimed")));
        expire();
        assertEquals(base, team.rules().buildSpeedMultiplier, 0.0001f);
    }

    @Test void surgeRestoresOnlyMultipliersStillOwnedByTheEvent(){
        start(SectorPresets.testingGrounds, Mode.NORMAL);
        var team = state.rules.defaultTeam;
        team.rules().buildSpeedMultiplier = 1.2f;
        team.rules().unitBuildSpeedMultiplier = 0.75f;
        trigger(SectorPresets.testingGrounds);
        assertEquals(1.38f, team.rules().buildSpeedMultiplier, 0.0001f);
        assertEquals(0.9f, team.rules().unitBuildSpeedMultiplier, 0.0001f);
        team.rules().buildSpeedMultiplier = 1.4f;
        reload();
        expire();
        assertEquals(1.4f, team.rules().buildSpeedMultiplier, 0.0001f);
        assertEquals(0.75f, team.rules().unitBuildSpeedMultiplier, 0.0001f);
    }

    @Test void recalibrationIsChargedOnceEvenAfterReload(){
        start(SectorPresets.biomassFacility, Mode.NORMAL);
        var team = state.rules.defaultTeam;
        team.core().items.set(Items.copper, 50);
        float build = team.rules().buildSpeedMultiplier, units = team.rules().unitBuildSpeedMultiplier;
        trigger(SectorPresets.biomassFacility);
        reload();
        assertEquals(build * 0.9f, team.rules().buildSpeedMultiplier, 0.0001f);
        assertEquals(units * 0.85f, team.rules().unitBuildSpeedMultiplier, 0.0001f);
        choose(0);
        reload();
        choose(0);
        assertEquals(30, team.core().items.get(Items.copper));
        assertEquals(build, team.rules().buildSpeedMultiplier, 0.0001f);
        assertEquals(units, team.rules().unitBuildSpeedMultiplier, 0.0001f);
    }

    @Test void gameOverFinishesBoostAndOldSavesDoNotAcquireNewEvents(){
        start(SectorPresets.testingGrounds, Mode.NORMAL);
        var team = state.rules.defaultTeam;
        float base = team.rules().buildSpeedMultiplier;
        trigger(SectorPresets.testingGrounds);
        Events.fire(new GameOverEvent(state.rules.waveTeam));
        assertEquals(base, team.rules().buildSpeedMultiplier, 0.0001f);
        assertTrue(CampaignIncidents.hud().isEmpty());
        logic.reset();
        start(SectorPresets.groundZero, Mode.NORMAL);
        assertFalse(state.rules.tags.getBool("incident.started"));
        state.rules.tags.remove("incident.version");
        reload();
        state.wave = 10;
        tick(5);
        assertFalse(state.rules.tags.getBool("incident.started"));
        assertTrue(CampaignIncidents.hud().isEmpty());
    }
}
