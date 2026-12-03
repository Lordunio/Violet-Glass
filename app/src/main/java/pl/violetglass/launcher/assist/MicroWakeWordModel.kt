package pl.violetglass.launcher.assist

import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer

class MicroWakeWordModel(
    val id: String,
    model: ByteBuffer,
    private val probabilityCutoff: Float,
    private val slidingWindowSize: Int
) : AutoCloseable {
    private val interpreter: Interpreter = Interpreter(model)
    private val inputTensorBuffer: TensorBuffer
    private val outputScale: Float
    private val outputZeroPoint: Int
    private val probabilities = ArrayDeque<Float>(slidingWindowSize)

    init {
        interpreter.allocateTensors()

        val inputDetails = interpreter.getInputTensor(0)
        require(inputDetails.shape().let { it.size == 3 && it[0] == 1 && it[1] in 1..32 && it[2] == 40 })
        require(inputDetails.dataType() in setOf(org.tensorflow.lite.DataType.INT8, org.tensorflow.lite.DataType.UINT8))
        val inputQuantParams = inputDetails.quantizationParams()
        inputTensorBuffer = TensorBuffer.create(
            inputDetails.dataType(),
            inputDetails.shape(),
            inputQuantParams.scale,
            inputQuantParams.zeroPoint
        )

        val outputDetails = interpreter.getOutputTensor(0)
        require(outputDetails.numElements() == 1 && outputDetails.dataType() == org.tensorflow.lite.DataType.UINT8)

        val outputQuantParams = outputDetails.quantizationParams()
        outputScale = outputQuantParams.scale
        outputZeroPoint = outputQuantParams.zeroPoint
    }

    fun processAudioFeatures(features: FloatArray): Boolean {
        if (features.isEmpty())
            return false

        inputTensorBuffer.put(features)
        if (!inputTensorBuffer.isComplete)
            return false

        val probability = getWakeWordProbability(inputTensorBuffer.getTensor())
        inputTensorBuffer.clear()
        return isWakeWordDetected(probability)
    }

    private fun getWakeWordProbability(input: ByteBuffer): Float {
        val output = Array(1) { ByteArray(1) }
        interpreter.run(input, output)
        val probability = (output[0][0].toUByte().toFloat() - outputZeroPoint) * outputScale
        return probability
    }

    private fun isWakeWordDetected(probability: Float): Boolean {

        if (probabilities.size == slidingWindowSize)
            probabilities.removeFirst()
        probabilities.add(probability)
        val detected = probabilities.size == slidingWindowSize && probabilities.average() > probabilityCutoff
        if (detected) {
            probabilities.clear()
            interpreter.resetVariableTensors()
        }
        return detected
    }

    override fun close() {
        interpreter.close()
    }
}
