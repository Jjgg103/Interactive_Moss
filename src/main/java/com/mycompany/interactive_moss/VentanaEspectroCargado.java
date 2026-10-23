package com.mycompany.interactive_moss;

import com.mycompany.interactive_moss.Python_Scripts.SpectrumPanel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JInternalFrame;

/**
 * Una ventana del escritorio con un espectro cargado de un archivo de texto (por ahora solo
 * se grafica). El archivo puede tener dos columnas (velocidad e intensidad) o una sola
 * (cuentas por canal); las líneas que no son números (cabeceras, comentarios) se ignoran.
 */
public class VentanaEspectroCargado extends JInternalFrame {

    private VentanaEspectroCargado(File archivo, ArrayList<Double> x, ArrayList<Double> y, boolean porCanal) {
        super("Espectro cargado: " + archivo.getName(), true, true, true, true);
        setToolTipText(archivo.getAbsolutePath());
        SpectrumPanel panel = new SpectrumPanel(x, y);
        panel.setColorLinea(Color.BLACK);
        if (porCanal) panel.setEjeX("Canal", "%.0f");
        add(panel, BorderLayout.CENTER);
    }

    /**
     * Lee el archivo y crea la ventana. Lanza IOException si no se puede leer o si no tiene
     * al menos dos puntos.
     */
    public static VentanaEspectroCargado cargar(File archivo) throws IOException {
        // ISO-8859-1 acepta cualquier byte: las cabeceras con tildes de otros programas no fallan
        List<String> lineas = Files.readAllLines(archivo.toPath(), StandardCharsets.ISO_8859_1);
        ArrayList<Double> x = new ArrayList<>();
        ArrayList<Double> y = new ArrayList<>();
        int columnas = 0;   // las de la primera línea con datos: el resto debe tener las mismas
        for (String linea : lineas) {
            double[] valores = numeros(linea);
            if (valores == null) continue;
            if (columnas == 0) columnas = Math.min(valores.length, 2);
            if (valores.length < columnas) continue;
            if (columnas == 1) {
                x.add((double) (x.size() + 1));   // canales numerados desde 1
                y.add(valores[0]);
            } else {
                x.add(valores[0]);
                y.add(valores[1]);
            }
        }
        if (x.size() < 2) {
            throw new IOException("No se encontraron datos numéricos (hacen falta al menos dos puntos).");
        }
        return new VentanaEspectroCargado(archivo, x, y, columnas == 1);
    }

    // Los números de una línea separados por espacios, tabuladores, comas o punto y coma;
    // null si la línea está vacía o tiene algo que no es un número
    private static double[] numeros(String linea) {
        String limpia = linea.trim();
        if (limpia.isEmpty()) return null;
        String[] partes = limpia.split("[\\s,;]+");
        double[] valores = new double[partes.length];
        try {
            for (int i = 0; i < partes.length; i++) valores[i] = Double.parseDouble(partes[i]);
        } catch (NumberFormatException e) {
            return null;
        }
        return valores;
    }
}
