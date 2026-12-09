package com.simplehearing.attendance.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FaceTemplatesTest {

    private static List<Double> vec(double v) { return java.util.Collections.nCopies(128, v); }

    @Test
    void olderFlatVectorIsDlibWithOneSample() {
        String json = new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(vec(0.1)).toString();
        FaceTemplates.Template t = FaceTemplates.parse(json);
        assertEquals("dlib", t.model());
        assertEquals(1, t.samples().size());
    }

    @Test
    void olderListOfSamplesIsDlib() throws Exception {
        String json = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(List.of(vec(0.1), vec(0.2)));
        FaceTemplates.Template t = FaceTemplates.parse(json);
        assertEquals("dlib", t.model());
        assertEquals(2, t.samples().size());
    }

    @Test
    void sfaceTemplateRoundTrips() throws Exception {
        String json = FaceTemplates.serialise("sface", List.of(vec(0.1), vec(0.2), vec(0.3)));
        FaceTemplates.Template t = FaceTemplates.parse(json);
        assertEquals("sface", t.model());
        assertEquals(3, t.samples().size());
        assertEquals("sface", FaceTemplates.modelOf(json));
    }

    @Test
    void missingOrUnknownModelMeansDlibAndNothingStoredMeansNull() throws Exception {
        assertEquals("dlib", FaceTemplates.normaliseModel(null));
        assertEquals("dlib", FaceTemplates.normaliseModel("something"));
        assertEquals("sface", FaceTemplates.normaliseModel("SFace"));
        assertNull(FaceTemplates.parse(null));
        assertNull(FaceTemplates.modelOf("not json"));
    }
}
