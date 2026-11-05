/*
 * Click nbfs://nbhost/SystemFileSystem/Templates/Licenses/license-default.txt to change this license
 * Click nbfs://nbhost/SystemFileSystem/Templates/Classes/Class.java to edit this template
 */
package com.mycompany.interactive_moss.Python_Scripts;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;

public class SpectrumPanel extends JPanel {
    private ArrayList<Double> voltajes;
    private ArrayList<Double> intensidades;
    private double minVoltaje, maxVoltaje, minIntensidad, maxIntensidad;
    private Color colorLinea = Color.BLUE;
    private String tituloX = "Velocidad (mm/s)";
    private String formatoX = "%.2f";

    public SpectrumPanel(ArrayList<Double> voltajes, ArrayList<Double> intensidades) {
        this.voltajes = voltajes;
        this.intensidades = intensidades;
        if (!voltajes.isEmpty()) {
            minVoltaje = voltajes.get(0);
            maxVoltaje = voltajes.get(0);
            minIntensidad = intensidades.get(0);
            maxIntensidad = intensidades.get(0);
            for (int i = 1; i < voltajes.size(); i++) {
                if (voltajes.get(i) < minVoltaje) minVoltaje = voltajes.get(i);
                if (voltajes.get(i) > maxVoltaje) maxVoltaje = voltajes.get(i);
                if (intensidades.get(i) < minIntensidad) minIntensidad = intensidades.get(i);
                if (intensidades.get(i) > maxIntensidad) maxIntensidad = intensidades.get(i);
            }
        }
        setPreferredSize(new Dimension(800, 400));
    }
    
    // Color de la línea del espectro (el de la ventana de simulación, el mismo que en el solapamiento)
    public void setColorLinea(Color color) {
        colorLinea = color;
        repaint();
    }

    // Título y formato de las marcas del eje X (p. ej. "Canal" con "%.0f")
    public void setEjeX(String titulo, String formato) {
        tituloX = titulo;
        formatoX = formato;
        repaint();
    }

    // Dentro de SpectrumPanel, después del constructor
    public void actualizarDesdeArchivo(String ruta) {
        actualizarDesdeArchivo(ruta, 0, 1);
    }

    // Lee las columnas columnaX y columnaY (desde 0) de un archivo con una línea de cabecera
    public void actualizarDesdeArchivo(String ruta, int columnaX, int columnaY) {
        TxT_Reader lector = new TxT_Reader();
        lector.setRuta(ruta);
        ArrayList<String> lineas = lector.ArxiV();
    
        ArrayList<Double> voltajes = new ArrayList<>();
        ArrayList<Double> intensidades = new ArrayList<>();
    
        for (int i = 1; i < lineas.size(); i++) { // omitir encabezado
            String linea = lineas.get(i).trim();
            if (linea.isEmpty()) continue;
                String[] partes = linea.split("\\s+");
            if (partes.length > Math.max(columnaX, columnaY)) {
                try {
                    voltajes.add(Double.parseDouble(partes[columnaX]));
                    intensidades.add(Double.parseDouble(partes[columnaY]));
                } catch (NumberFormatException e) {
                    System.out.println("Línea ignorada: " + linea);
                }
            }
        }
        setDatos(voltajes, intensidades);
    }

    public void setDatos(ArrayList<Double> voltajes, ArrayList<Double> intensidades) {
        this.voltajes = voltajes;
        this.intensidades = intensidades;
        // Recalcular rangos
        if (!voltajes.isEmpty()) {
            minVoltaje = voltajes.get(0);
            maxVoltaje = voltajes.get(0);
            minIntensidad = intensidades.get(0);
            maxIntensidad = intensidades.get(0);
            for (int i = 1; i < voltajes.size(); i++) {
                if (voltajes.get(i) < minVoltaje) minVoltaje = voltajes.get(i);
                if (voltajes.get(i) > maxVoltaje) maxVoltaje = voltajes.get(i);
                if (intensidades.get(i) < minIntensidad) minIntensidad = intensidades.get(i);
                if (intensidades.get(i) > maxIntensidad) maxIntensidad = intensidades.get(i);
            }
        }
        repaint(); // Redibujar el panel
    }

        @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        if (voltajes == null || voltajes.isEmpty()) return;

        Graphics2D g2 = (Graphics2D) g;
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        int width = getWidth();
        int height = getHeight();
        int margin = 50;

        // Ejes
        g2.setColor(Color.BLACK);
        g2.drawLine(margin, height - margin, width - margin, height - margin); // eje X
        g2.drawLine(margin, margin, margin, height - margin);                  // eje Y

        // Cuadrícula
        g2.setColor(new Color(220, 220, 220));
        int divisionesX = 10;
        int divisionesY = 8;

        // Líneas verticales (cuadrícula X)
        for (int i = 0; i <= divisionesX; i++) {
            int x = margin + i * (width - 2 * margin) / divisionesX;
            g2.drawLine(x, margin, x, height - margin);
        }

        // Líneas horizontales (cuadrícula Y)
        for (int i = 0; i <= divisionesY; i++) {
            int y = margin + i * (height - 2 * margin) / divisionesY;
            g2.drawLine(margin, y, width - margin, y);
        }

        // Rango del eje Y: si el espectro es plano (sin resonancia) se abre un margen alrededor
        // del valor; con un rango nulo la escala sería infinita y todas las marcas iguales
        double yMin = minIntensidad, yMax = maxIntensidad;
        double tolerancia = 1e-9 * Math.max(1.0, Math.abs(yMax));
        if (yMax - yMin < tolerancia) {
            // Paso redondo de ~1 % del valor (0.01 para 0.75), con el valor en la marca central
            double paso = Math.abs(yMax) > 0
                    ? Math.pow(10, Math.round(Math.log10(Math.abs(yMax) * 0.01))) : 0.25;
            yMin -= paso * divisionesY / 2.0;
            yMax += paso * divisionesY / 2.0;
        }
        double xMin = minVoltaje, xMax = maxVoltaje;
        if (xMax - xMin <= 0) { xMin -= 1; xMax += 1; }
        // Decimales suficientes para que dos marcas seguidas no muestren el mismo número
        double pasoY = (yMax - yMin) / divisionesY;
        int decimalesY = Math.max(2, Math.min(8, (int) Math.ceil(-Math.log10(pasoY) - 1e-9)));
        String formatoY = "%." + decimalesY + "f";

        // Escalas para convertir datos a píxeles
        double escalaX = (width - 2 * margin) / (xMax - xMin);
        double escalaY = (height - 2 * margin) / (yMax - yMin);

        // ----- Dibujar marcas y números en el eje X -----
        g2.setColor(Color.BLACK);
        FontMetrics fm = g2.getFontMetrics();
        for (int i = 0; i <= divisionesX; i++) {
            int x = margin + i * (width - 2 * margin) / divisionesX;
            double valor = xMin + i * (xMax - xMin) / divisionesX;
            String etiqueta = String.format(formatoX, valor);
        
            // Pequeña marca en el eje
            g2.drawLine(x, height - margin - 3, x, height - margin + 3);
        
            // Etiqueta centrada debajo de la marca
            int anchoTexto = fm.stringWidth(etiqueta);
            g2.drawString(etiqueta, x - anchoTexto / 2, height - margin + 15);
        }

        // ----- Dibujar marcas y números en el eje Y -----
        // Corrección: (height - margin - ...) para que el mínimo empiece abajo
        for (int i = 0; i <= divisionesY; i++) {
            int y = height - margin - i * (height - 2 * margin) / divisionesY;
            double valor = yMin + i * pasoY;
            String etiqueta = String.format(formatoY, valor);
        
            // Pequeña marca en el eje
            g2.drawLine(margin - 3, y, margin + 3, y);
        
            // Etiqueta a la izquierda, alineada a la derecha
            int anchoTexto = fm.stringWidth(etiqueta);
            g2.drawString(etiqueta, margin - anchoTexto - 10, y + fm.getAscent() / 2 - 2);
        }

        // ----- Dibujar línea del espectro -----
        g2.setColor(colorLinea);
        g2.setStroke(new BasicStroke(1.5f));
        for (int i = 0; i < voltajes.size() - 1; i++) {
            int x1 = margin + (int) ((voltajes.get(i) - xMin) * escalaX);
            int y1 = height - margin - (int) ((intensidades.get(i) - yMin) * escalaY);
            int x2 = margin + (int) ((voltajes.get(i + 1) - xMin) * escalaX);
            int y2 = height - margin - (int) ((intensidades.get(i + 1) - yMin) * escalaY);
            g2.drawLine(x1, y1, x2, y2);
        }
        g2.setStroke(new BasicStroke(1f));

        // ----- Títulos de los ejes -----
        g2.setColor(Color.BLACK);
        
        // Eje X: Centrado dinámicamente respecto al espacio del gráfico
        int anchoTituloX = fm.stringWidth(tituloX);
        g2.drawString(tituloX, margin + (width - 2 * margin) / 2 - anchoTituloX / 2, height - 15);
    
        // Eje Y: Rotado 90 grados hacia arriba y centrado verticalmente
        String tituloY = "Intensidad";
        int anchoTituloY = fm.stringWidth(tituloY);
        
        // Coordenadas base en el margen izquierdo
        int posX = 15; 
        int posY = margin + (height - 2 * margin) / 2 + anchoTituloY / 2; // Centrado en el eje Y físico

        // Aplicamos la rotación
        g2.rotate(Math.toRadians(-90), posX, posY);
        g2.drawString(tituloY, posX, posY);
        g2.rotate(-Math.toRadians(-90), posX, posY); // Revertimos rotación
    }


    // Método estático para cargar desde archivo y devolver un SpectrumPanel listo
    public static SpectrumPanel cargarDesdeArchivo(String ruta) {
        TxT_Reader lector = new TxT_Reader();
        lector.setRuta(ruta);
        ArrayList<String> lineas = lector.ArxiV();

        ArrayList<Double> voltajes = new ArrayList<>();
        ArrayList<Double> intensidades = new ArrayList<>();

        for (int i = 1; i < lineas.size(); i++) { // omitir encabezado
            String linea = lineas.get(i).trim();
            if (linea.isEmpty()) continue;
            String[] partes = linea.split("\\s+");
            if (partes.length >= 2) {
                try {
                    voltajes.add(Double.parseDouble(partes[0]));
                    intensidades.add(Double.parseDouble(partes[1]));
                } catch (NumberFormatException e) {
                    System.out.println("Línea ignorada: " + linea);
                }
            }
        }
        return new SpectrumPanel(voltajes, intensidades);
    }
}