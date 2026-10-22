package com.mycompany.interactive_moss.Python_Scripts;

/**
 * Una fase de la aleación: los parámetros de Nexus con que se generó el último espectro
 * de una ventana de simulación (en modo físico, ya traducidos). Es lo que necesita el
 * solapamiento, que calcula todas las fases juntas en una sola muestra.
 *
 * numero: número de la ventana (también fija su color); modo: "Nexus" o "Físico, 300 K";
 * velocidadMin y velocidadMax: el eje X de la ventana (el solapamiento parte de todos ellos).
 */
public record ParametrosFase(int numero, String material, String isotopo, String modo,
        double campoMagnetico, double campoTheta, boolean isotropico, double isomerShift,
        double cuadrupolo, double cuadrupoloAlpha, double cuadrupoloBeta, double cuadrupoloGamma,
        double asimetria, double ensanchamiento, double lambMoessbauer, double espesorNm,
        double velocidadMin, double velocidadMax) {

    // Valores actuales de los controles de una ventana (los mismos que recibe "Generar espectro")
    public static ParametrosFase desde(int numero, String material, String isotopo, HyperfineParameter h) {
        return new ParametrosFase(numero, material, isotopo, h.descripcionModo(),
                h.getMagneticField(), h.getMagneticTheta(), h.getIsotropic(), h.getIsomerShift(),
                h.getQuadrupole(), h.getQuadrupoleAlpha(), h.getQuadrupoleBeta(), h.getQuadrupoleGamma(),
                h.getQuadrupoleAsymmetry(), h.getBroadening(), h.getLambMoessbauer(), h.getEspesor(),
                h.getVelocidadMin(), h.getVelocidadMax());
    }

    public String nombre() {
        return "#" + numero + " " + material;
    }

    // Objeto JSON de la fase para "moss_engine solapar" (las claves son las de crear_material).
    // Double.toString usa siempre el punto decimal, sea cual sea el idioma del sistema.
    String json(double fraccion) {
        return "{\"nombre\": " + texto(nombre())
                + ", \"fraccion\": " + fraccion
                + ", \"material\": " + texto(material)
                + ", \"campo_magnetico\": " + campoMagnetico
                + ", \"campo_theta\": " + campoTheta
                + ", \"isotropico\": " + isotropico
                + ", \"isomer_shift\": " + isomerShift
                + ", \"cuadrupolo\": " + cuadrupolo
                + ", \"cuadrupolo_alpha\": " + cuadrupoloAlpha
                + ", \"cuadrupolo_beta\": " + cuadrupoloBeta
                + ", \"cuadrupolo_gamma\": " + cuadrupoloGamma
                + ", \"cuadrupolo_asimetria\": " + asimetria
                + ", \"ensanchamiento\": " + ensanchamiento
                + ", \"lamb_moessbauer\": " + lambMoessbauer + "}";
    }

    // Cadena JSON entre comillas
    static String texto(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
