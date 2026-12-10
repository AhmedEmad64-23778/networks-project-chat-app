package edu.guc.chat.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.util.List;
import java.util.Map;

import org.junit.Test;

import edu.guc.chat.client.LoadRunner;

public class LoadRunnerTest {

    @Test
    public void optionsAreReadAsKeyValuePairs() {
        Map<String, String> o = LoadRunner.parseOptions(new String[] {"protocol=pipe", "clients=5,10", "label=near router"});
        assertEquals("pipe", o.get("protocol"));
        assertEquals("5,10", o.get("clients"));
        assertEquals("near router", o.get("label"));
    }

    @Test
    public void unknownOrMalformedOptionsAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> LoadRunner.parseOptions(new String[] {"colour=red"}));
        assertThrows(IllegalArgumentException.class, () -> LoadRunner.parseOptions(new String[] {"clients"}));
    }

    @Test
    public void protocolBothMeansJsonThenPipe() {
        assertEquals(List.of("json", "pipe"), LoadRunner.protocols("both"));
        assertEquals(List.of("pipe"), LoadRunner.protocols("PIPE"));
        assertThrows(IllegalArgumentException.class, () -> LoadRunner.protocols("xml"));
    }

    @Test
    public void numberListsAreParsedAndChecked() {
        assertEquals(List.of(5, 10, 20), LoadRunner.numbers("clients", "5, 10,20", 2));
        assertThrows(IllegalArgumentException.class, () -> LoadRunner.numbers("clients", "1", 2));
        assertThrows(IllegalArgumentException.class, () -> LoadRunner.numbers("clients", "five", 2));
    }

    @Test
    public void csvFieldsWithCommasOrQuotesAreQuoted() {
        assertEquals("near-router", LoadRunner.csv("near-router"));
        assertEquals("\"far, 2 walls\"", LoadRunner.csv("far, 2 walls"));
        assertEquals("\"say \"\"hi\"\"\"", LoadRunner.csv("say \"hi\""));
    }

    @Test
    public void everyCsvLineHasTheSameNumberOfColumnsAsTheHeader() {
        LoadRunner.Setup setup = new LoadRunner.Setup("json", 5, 20, 100, 100, "localhost", "near, router");
        LoadRunner.Result result = new LoadRunner.Result(setup, 160, 100, 100, 100, 0, 0, 2500,
                List.of(3L, 4L, 5L), List.of(6L, 7L, 8L));
        String line = LoadRunner.csvLine(result);
        // the label contains a comma but is quoted, so count the columns without it
        String withoutLabel = line.replace("\"near, router\"", "label");
        assertEquals(LoadRunner.CSV_HEADER.split(",").length, withoutLabel.split(",", -1).length);
        assertEquals(0, result.lost());
        assertEquals(40.0, result.throughput(), 0.0001);
    }
}
