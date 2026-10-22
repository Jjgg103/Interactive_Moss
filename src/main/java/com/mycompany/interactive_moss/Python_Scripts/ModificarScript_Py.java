package com.mycompany.interactive_moss.Python_Scripts;

import java.io.IOException;
import java.util.List;

public class ModificarScript_Py {
    private String material;
    private String isotopo;
    private double magneticField;
    private double magneticTheta;
    private boolean isotropic;
    private double isomerShift;
    private double quadrupole;
    private double quadrupoleAlpha;
    private double quadrupoleBeta;
    private double quadrupoleGamma;
    private double quadrupoleAsymmetry;
    private double broadening;
    private double lambMoessbauer;
    private double espesor = 5000;  // nm
    private double velocidadMin = -10.0;
    private double velocidadMax = 10.0;
    private int canales = 512;
    private String onda = "lineal";
    private String rutaCanales;   // con forma de onda: espectro por canal, sin plegar

    // Setters para material e isótopo
    public void setMaterial(String m) { this.material = m; }
    public void setIsotopo(String i) { this.isotopo = i; }

    // Setters para hiperfinos
    public void setMagneticField(double value) { this.magneticField = value; }
    public void setMagneticTheta(double value) { this.magneticTheta = value; }
    public void setIsotropic(boolean value) { this.isotropic = value; }
    public void setIsomerShift(double value) { this.isomerShift = value; }
    public void setQuadrupole(double value) { this.quadrupole = value; }
    public void setQuadrupoleAlpha(double value) { this.quadrupoleAlpha = value; }
    public void setQuadrupoleBeta(double value) { this.quadrupoleBeta = value; }
    public void setQuadrupoleGamma(double value) { this.quadrupoleGamma = value; }
    public void setQuadrupoleAsymmetry(double value) { this.quadrupoleAsymmetry = value; }
    public void setBroadening(double value) { this.broadening = value; }
    public void setLambMoessbauer(double value) { this.lambMoessbauer = value; }
    public void setEspesor(double nm) { this.espesor = nm; }

    // Intervalo del eje X (mm/s)
    public void setVelocidades(double min, double max) { this.velocidadMin = min; this.velocidadMax = max; }
    public void setCanales(int canales) { this.canales = canales; }

    // Forma de onda del transductor ("lineal", "triangular", "sinusoidal" o "cuadrada") y archivo
    // donde se escribe el espectro por canal; rutaSalida recibe entonces el espectro plegado
    public void setOnda(String onda, String rutaCanales) { this.onda = onda; this.rutaCanales = rutaCanales; }

    // Calcula el espectro con el motor y lo guarda en rutaSalida.
    // Los parámetros se pasan como argumentos: el motor empaquetado no se puede modificar.
    // Double.toString usa siempre el punto decimal, sea cual sea el idioma del sistema.
    public void run(String rutaSalida) throws IOException, InterruptedException {
        List<String> comando = Configuracion.comandoMotor();
        comando.addAll(List.of("espectro",
                "--material", material,
                "--isotopo", isotopo,
                "--campo-magnetico", Double.toString(magneticField),
                "--campo-theta", Double.toString(magneticTheta),
                "--isomer-shift", Double.toString(isomerShift),
                "--cuadrupolo", Double.toString(quadrupole),
                "--cuadrupolo-alpha", Double.toString(quadrupoleAlpha),
                "--cuadrupolo-beta", Double.toString(quadrupoleBeta),
                "--cuadrupolo-gamma", Double.toString(quadrupoleGamma),
                "--cuadrupolo-asimetria", Double.toString(quadrupoleAsymmetry),
                "--ensanchamiento", Double.toString(broadening),
                "--lamb-moessbauer", Double.toString(lambMoessbauer),
                "--espesor", Double.toString(espesor),
                // Con "=" para que argparse no tome un valor negativo por una opción
                "--velocidad-min=" + velocidadMin,
                "--velocidad-max=" + velocidadMax,
                "--canales", Integer.toString(canales),
                "--onda", onda,
                "--salida", rutaSalida));
        if (!onda.equals("lineal") && rutaCanales != null) {
            comando.addAll(List.of("--salida-canales", rutaCanales));
        }
        if (isotropic) {
            comando.add("--isotropico");
        }
        EjecutarPython.ejecutar(comando);
    }
}
